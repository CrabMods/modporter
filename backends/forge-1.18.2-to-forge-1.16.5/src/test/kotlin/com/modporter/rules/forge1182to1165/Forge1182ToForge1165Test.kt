package com.modporter.rules.forge1182to1165

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.FieldInfo
import javassist.bytecode.MethodInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

class Forge1182ToForge1165Test {
    @TempDir
    lateinit var tempDir: Path

    private fun classBytes(
        fqn: String,
        superFqn: String = "java.lang.Object",
        isInterface: Boolean = false,
        interfaces: List<String> = emptyList(),
        fields: List<Pair<String, String>> = emptyList(),
        methods: List<Pair<String, String>> = emptyList(),
        varargMethods: Set<String> = emptySet(),
        signatures: Map<String, String> = emptyMap(),
        constants: Map<String, Int> = emptyMap(),
        finalFields: Set<String> = emptySet(),
        fieldSignatures: Map<String, String> = emptyMap(),
        staticMethods: Set<String> = emptySet(),
    ): ByteArray {
        val cf = ClassFile(isInterface, fqn, superFqn)
        cf.accessFlags = if (isInterface) {
            AccessFlag.PUBLIC or AccessFlag.INTERFACE or AccessFlag.ABSTRACT
        } else {
            AccessFlag.PUBLIC or AccessFlag.SUPER
        }
        if (interfaces.isNotEmpty()) {
            cf.interfaces = interfaces.toTypedArray()
        }
        val cp = cf.constPool
        for ((name, desc) in fields) {
            val fi = FieldInfo(cp, name, desc)
            fieldSignatures[name]?.let { fi.addAttribute(javassist.bytecode.SignatureAttribute(cp, it)) }
            fi.accessFlags = AccessFlag.PUBLIC
            if (name in finalFields) fi.accessFlags = fi.accessFlags or AccessFlag.FINAL
            constants[name]?.let { value ->
                fi.accessFlags = AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.FINAL
                fi.addAttribute(javassist.bytecode.ConstantAttribute(cp, cp.addIntegerInfo(value)))
            }
            cf.addField(fi)
        }
        for ((name, desc) in methods) {
            val mi = MethodInfo(cp, name, desc)
            mi.accessFlags = if (isInterface) AccessFlag.PUBLIC or AccessFlag.ABSTRACT else AccessFlag.PUBLIC
            if (name in staticMethods) mi.accessFlags = mi.accessFlags or AccessFlag.STATIC
            if (name in varargMethods) mi.accessFlags = AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.VARARGS
            signatures[name]?.let { mi.addAttribute(javassist.bytecode.SignatureAttribute(cp, it)) }
            cf.addMethod(mi)
        }
        val baos = java.io.ByteArrayOutputStream()
        DataOutputStream(baos).use { cf.write(it) }
        return baos.toByteArray()
    }

    private fun buildSyntheticJar(jarPath: Path, classes: List<Pair<String, ByteArray>>): Path {
        JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
            for ((cn, bytes) in classes) {
                jos.putNextEntry(JarEntry(cn.replace('.', '/') + ".class"))
                jos.write(bytes)
                jos.closeEntry()
            }
        }
        return jarPath
    }

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(Files.readAllBytes(path))
        return HexFormat.of().formatHex(digest.digest())
    }

    private fun makeSdkPair(
        statusDescriptor: String = "Lnet/minecraftforge/fml/VersionChecker\$Status;",
        mixinVersions: Pair<String, String>? = null,
        imcTargetElement: String = "net/minecraftforge/fml/InterModComms\$IMCMessage",
        changesValue: String = "java/lang/String",
        targetI18nVarargs: Boolean = true,
    ): SdkPair {
        val result = "net.minecraftforge.fml.VersionChecker\$CheckResult"
        val components = listOf(
            "status" to "Lnet/minecraftforge/fml/VersionChecker\$Status;",
            "target" to "Lorg/apache/maven/artifact/versioning/ComparableVersion;",
            "changes" to "Ljava/util/Map;",
            "url" to "Ljava/lang/String;",
        )
        val sdkDir = Files.createDirectories(tempDir.resolve("sdk-${System.nanoTime()}"))
        val event = "net.minecraftforge.fml.event.lifecycle.InterModProcessEvent"
        fun imcEvent(element: String) = event to classBytes(
            event,
            methods = listOf("getIMCStream" to "()Ljava/util/stream/Stream;"),
            signatures = mapOf("getIMCStream" to "()Ljava/util/stream/Stream<L$element;>;"),
        )
        val movedSrc = buildSyntheticJar(
            sdkDir.resolve("source-1182.jar"),
            listOf(
                "net.minecraftforge.fml.VersionChecker" to classBytes("net.minecraftforge.fml.VersionChecker"),
                "net.minecraftforge.fml.VersionChecker\$Status" to classBytes("net.minecraftforge.fml.VersionChecker\$Status"),
                result to classBytes(result, "java.lang.Record",
                    methods = components.map { (name, desc) -> name to "()$desc" },
                    signatures = mapOf("changes" to "()Ljava/util/Map<Ljava/lang/String;Ljava/lang/String;>;"),
                ),
                "net.minecraft.world.level.Level" to classBytes(
                    "net.minecraft.world.level.Level",
                    interfaces = listOf("net.minecraft.world.level.BlockGetter"),
                    fields = listOf("isClientSide" to "Z"),
                    methods = listOf(
                        "playSound" to "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/core/BlockPos;Lnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FF)V",
                        "playSound" to "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FF)V",
                        "getBlockEntity" to "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/entity/BlockEntity;",
                    ),
                ),
                "net.minecraft.sounds.SoundEvent" to classBytes("net.minecraft.sounds.SoundEvent"),
                "net.minecraft.sounds.SoundSource" to classBytes("net.minecraft.sounds.SoundSource"),
                "net.minecraft.ChatFormatting" to classBytes(
                    "net.minecraft.ChatFormatting",
                    fields = listOf("RED" to "Lnet/minecraft/ChatFormatting;"),
                ),
                "net.minecraft.network.chat.Style" to classBytes("net.minecraft.network.chat.Style"),
                "net.minecraft.network.chat.FormattedText" to classBytes(
                    "net.minecraft.network.chat.FormattedText",
                    isInterface = true,
                    fields = listOf("EMPTY" to "Lnet/minecraft/network/chat/FormattedText;"),
                ),
                "net.minecraft.network.chat.Component" to classBytes(
                    "net.minecraft.network.chat.Component",
                    isInterface = true,
                    interfaces = listOf("net.minecraft.network.chat.FormattedText"),
                    methods = listOf("copy" to "()Lnet/minecraft/network/chat/MutableComponent;"),
                ),
                "net.minecraft.network.chat.TextComponent" to classBytes(
                    "net.minecraft.network.chat.TextComponent",
                    interfaces = listOf("net.minecraft.network.chat.MutableComponent"),
                    fields = listOf("EMPTY" to "Lnet/minecraft/network/chat/Component;"),
                ),
                "net.minecraft.network.chat.MutableComponent" to classBytes(
                    "net.minecraft.network.chat.MutableComponent",
                    isInterface = true,
                    interfaces = listOf("net.minecraft.network.chat.Component"),
                    methods = listOf(
                        "withStyle" to "(Lnet/minecraft/ChatFormatting;)Lnet/minecraft/network/chat/MutableComponent;",
                        "withStyle" to "([Lnet/minecraft/ChatFormatting;)Lnet/minecraft/network/chat/MutableComponent;",
                        "withStyle" to "(Lnet/minecraft/network/chat/Style;)Lnet/minecraft/network/chat/MutableComponent;",
                        "withStyle" to "(Ljava/util/function/UnaryOperator;)Lnet/minecraft/network/chat/MutableComponent;",
                    ),
                ),
                "net.minecraft.network.chat.TranslatableComponent" to classBytes(
                    "net.minecraft.network.chat.TranslatableComponent",
                    interfaces = listOf("net.minecraft.network.chat.MutableComponent"),
                ),
                "com.mojang.blaze3d.vertex.PoseStack" to classBytes("com.mojang.blaze3d.vertex.PoseStack"),
                "net.minecraft.util.FormattedCharSequence" to classBytes("net.minecraft.util.FormattedCharSequence", isInterface = true),
                "net.minecraft.client.gui.Font" to classBytes(
                    "net.minecraft.client.gui.Font",
                    methods = listOf(
                        "draw" to "(Lcom/mojang/blaze3d/vertex/PoseStack;Ljava/lang/String;FFI)I",
                        "draw" to "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/network/chat/Component;FFI)I",
                        "draw" to "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/util/FormattedCharSequence;FFI)I",
                    ),
                ),
                "net.minecraft.client.gui.screens.Screen" to classBytes(
                    "net.minecraft.client.gui.screens.Screen",
                    fields = listOf(
                        "font" to "Lnet/minecraft/client/gui/Font;",
                        "title" to "Lnet/minecraft/network/chat/Component;",
                    ),
                ),
                "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen" to classBytes(
                    "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen",
                    superFqn = "net.minecraft.client.gui.screens.Screen",
                    methods = listOf("containerTick" to "()V"),
                ),
                "net.minecraft.world.entity.player.Abilities" to classBytes(
                    "net.minecraft.world.entity.player.Abilities",
                    fields = listOf("instabuild" to "Z"),
                ),
                "net.minecraft.network.protocol.Packet" to classBytes("net.minecraft.network.protocol.Packet", isInterface = true),
                "net.minecraft.network.protocol.game.ClientGamePacketListener" to classBytes("net.minecraft.network.protocol.game.ClientGamePacketListener", isInterface = true),
                "net.minecraft.core.Vec3i" to classBytes("net.minecraft.core.Vec3i"),
                "net.minecraft.core.BlockPos" to classBytes(
                    "net.minecraft.core.BlockPos",
                    superFqn = "net.minecraft.core.Vec3i",
                    methods = listOf("below" to "()Lnet/minecraft/core/BlockPos;"),
                ),
                "net.minecraft.world.level.block.entity.BlockEntity" to classBytes(
                    "net.minecraft.world.level.block.entity.BlockEntity",
                    fields = listOf("level" to "Lnet/minecraft/world/level/Level;"),
                    methods = listOf(
                        "setRemoved" to "()V",
                        "setChanged" to "()V",
                        "saveAdditional" to "(Lnet/minecraft/nbt/CompoundTag;)V",
                        "load" to "(Lnet/minecraft/nbt/CompoundTag;)V",
                    ),
                ),
                "net.minecraft.world.level.block.entity.BlockEntityType" to classBytes(
                    "net.minecraft.world.level.block.entity.BlockEntityType",
                    methods = listOf("isValid" to "(Lnet/minecraft/world/level/block/state/BlockState;)Z"),
                ),
                "net.minecraft.core.Registry" to classBytes(
                    "net.minecraft.core.Registry",
                    fields = listOf(
                        "BLOCK_REGISTRY" to "Lnet/minecraft/resources/ResourceKey;",
                        "ITEM_REGISTRY" to "Lnet/minecraft/resources/ResourceKey;",
                        "ENTITY_TYPE_REGISTRY" to "Lnet/minecraft/resources/ResourceKey;",
                        "FLUID_REGISTRY" to "Lnet/minecraft/resources/ResourceKey;",
                        "BIOME_REGISTRY" to "Lnet/minecraft/resources/ResourceKey;",
                    ),
                ),
                "net.minecraft.core.MappedRegistry" to classBytes(
                    "net.minecraft.core.MappedRegistry",
                    superFqn = "net.minecraft.core.Registry",
                    methods = listOf("unfreeze" to "()Lnet/minecraft/core/Registry;"),
                ),
                "net.minecraft.resources.ResourceKey" to classBytes("net.minecraft.resources.ResourceKey"),
                "net.minecraftforge.registries.GameData" to classBytes(
                    "net.minecraftforge.registries.GameData",
                    methods = listOf("unfreezeData" to "()V"),
                ),
                "net.minecraft.client.renderer.entity.EntityRenderers" to classBytes("net.minecraft.client.renderer.entity.EntityRenderers"),
                "net.minecraft.client.renderer.blockentity.BlockEntityRenderers" to classBytes("net.minecraft.client.renderer.blockentity.BlockEntityRenderers"),
                "net.minecraft.client.renderer.blockentity.BlockEntityRenderer" to classBytes(
                    "net.minecraft.client.renderer.blockentity.BlockEntityRenderer",
                    isInterface = true,
                    methods = listOf(
                        "shouldRenderOffScreen" to "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Z",
                        "getViewDistance" to "()I",
                    ),
                ),
                "net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher" to classBytes(
                    "net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher",
                    fields = listOf("font" to "Lnet/minecraft/client/gui/Font;"),
                ),
                "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider" to classBytes(
                    "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider",
                    isInterface = true,
                ),
                "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider\$Context" to classBytes(
                    "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider\$Context",
                    methods = listOf(
                        "getBlockEntityRenderDispatcher" to "()Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher;",
                        "getFont" to "()Lnet/minecraft/client/gui/Font;",
                        "getBlockRenderDispatcher" to "()Ljava/lang/Object;",
                        "bakeLayer" to "(Ljava/lang/Object;)Ljava/lang/Object;",
                    ),
                ),
                "net.minecraft.client.renderer.entity.ItemRenderer" to classBytes(
                    "net.minecraft.client.renderer.entity.ItemRenderer",
                    methods = listOf(
                        "getModel" to "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/LivingEntity;I)Lnet/minecraft/client/resources/model/BakedModel;",
                    ),
                ),
                "net.minecraft.client.Camera" to classBytes(
                    "net.minecraft.client.Camera",
                    methods = listOf("getPosition" to "()Lnet/minecraft/world/phys/Vec3;"),
                ),
                "net.minecraft.world.entity.ai.control.LookControl" to classBytes(
                    "net.minecraft.world.entity.ai.control.LookControl",
                ),
                "net.minecraft.server.MinecraftServer" to classBytes(
                    "net.minecraft.server.MinecraftServer",
                    fields = listOf("playerDataStorage" to "Ljava/lang/Object;"),
                ),
                "net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen" to classBytes(
                    "net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen",
                    superFqn = "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen",
                ),
                "net.minecraft.core.particles.ParticleTypes" to classBytes(
                    "net.minecraft.core.particles.ParticleTypes",
                    fields = listOf(
                        "FLAME" to "Ljava/lang/Object;",
                        "GLOW_SQUID_INK" to "Ljava/lang/Object;",
                        "ELECTRIC_SPARK" to "Ljava/lang/Object;",
                    ),
                ),
                "net.minecraft.world.level.block.entity.BlockEntityType\$Builder" to classBytes(
                    "net.minecraft.world.level.block.entity.BlockEntityType\$Builder",
                    methods = listOf("of" to "(Ljava/lang/Object;[Lnet/minecraft/world/level/block/Block;)Lnet/minecraft/world/level/block/entity/BlockEntityType\$Builder;"),
                ),
                "net.minecraft.world.level.block.entity.SignBlockEntity" to classBytes(
                    "net.minecraft.world.level.block.entity.SignBlockEntity",
                    superFqn = "net.minecraft.world.level.block.entity.BlockEntity",
                    methods = listOf("<init>" to "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V"),
                ),
                "net.minecraft.world.level.block.EntityBlock" to classBytes("net.minecraft.world.level.block.EntityBlock", isInterface = true),
                "net.minecraft.world.level.block.BaseEntityBlock" to classBytes(
                    "net.minecraft.world.level.block.BaseEntityBlock",
                    superFqn = "net.minecraft.world.level.block.Block",
                    interfaces = listOf("net.minecraft.world.level.block.EntityBlock"),
                ),
                "net.minecraft.world.level.block.entity.BlockEntityTicker" to classBytes(
                    "net.minecraft.world.level.block.entity.BlockEntityTicker",
                    isInterface = true,
                ),
                "net.minecraftforge.common.extensions.IForgeBlock" to classBytes(
                    "net.minecraftforge.common.extensions.IForgeBlock",
                    isInterface = true,
                    methods = listOf(
                        "isValidSpawn" to "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Ljava/lang/Object;Ljava/lang/Object;)Z",
                        "getFriction" to "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)F",
                        "getLightEmission" to "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)I",
                    ),
                ),
                "net.minecraftforge.common.extensions.IForgeBlockState" to classBytes(
                    "net.minecraftforge.common.extensions.IForgeBlockState",
                    isInterface = true,
                    methods = listOf(
                        "getFriction" to "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)F",
                        "canRedstoneConnectTo" to "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z",
                        "getLightEmission" to "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)I",
                    ),
                ),
                "net.minecraftforge.client.extensions.IForgeBakedModel" to classBytes(
                    "net.minecraftforge.client.extensions.IForgeBakedModel",
                    isInterface = true,
                    methods = listOf("getParticleIcon" to "(Ljava/lang/Object;)Ljava/lang/Object;"),
                ),
                "net.minecraftforge.client.MinecraftForgeClient" to classBytes(
                    "net.minecraftforge.client.MinecraftForgeClient",
                    methods = listOf("getRenderType" to "()Ljava/lang/Object;"),
                ),
                "net.minecraftforge.registries.IForgeRegistry" to classBytes(
                    "net.minecraftforge.registries.IForgeRegistry",
                    isInterface = true,
                    methods = listOf("tags" to "()Lnet/minecraftforge/registries/tags/ITagManager;"),
                ),
                "net.minecraftforge.registries.tags.ITagManager" to classBytes(
                    "net.minecraftforge.registries.tags.ITagManager",
                    isInterface = true,
                    methods = listOf(
                        "getTag" to "(Lnet/minecraft/tags/TagKey;)Lnet/minecraftforge/registries/tags/ITag;",
                        "createTagKey" to "(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/tags/TagKey;",
                    ),
                ),
                "net.minecraftforge.registries.tags.ITag" to classBytes(
                    "net.minecraftforge.registries.tags.ITag",
                    isInterface = true,
                    methods = listOf(
                        "contains" to "(Ljava/lang/Object;)Z",
                        "isEmpty" to "()Z",
                        "stream" to "()Ljava/util/stream/Stream;",
                    ),
                ),
                "net.minecraftforge.registries.ForgeRegistries" to classBytes(
                    "net.minecraftforge.registries.ForgeRegistries",
                    fields = listOf(
                        "BLOCK_ENTITIES" to "Ljava/lang/Object;",
                        "BLOCKS" to "Lnet/minecraftforge/registries/IForgeRegistry;",
                        "ITEMS" to "Lnet/minecraftforge/registries/IForgeRegistry;",
                        "ENTITIES" to "Lnet/minecraftforge/registries/IForgeRegistry;",
                        "FLUIDS" to "Lnet/minecraftforge/registries/IForgeRegistry;",
                        "BIOMES" to "Lnet/minecraftforge/registries/IForgeRegistry;",
                    ),
                ),
                "net.minecraft.tags.TagKey" to classBytes(
                    "net.minecraft.tags.TagKey",
                    methods = listOf(
                        "create" to "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/tags/TagKey;",
                        "location" to "()Lnet/minecraft/resources/ResourceLocation;",
                        "codec" to "(Lnet/minecraft/resources/ResourceKey;)Ljava/lang/Object;",
                    ),
                ),
                "net.minecraft.tags.BlockTags" to classBytes(
                    "net.minecraft.tags.BlockTags",
                    fields = listOf(
                        "LOGS" to "Lnet/minecraft/tags/TagKey;",
                        "CANDLES" to "Lnet/minecraft/tags/TagKey;",
                    ),
                    methods = listOf("create" to "(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/tags/TagKey;"),
                ),
                "net.minecraft.tags.ItemTags" to classBytes(
                    "net.minecraft.tags.ItemTags",
                    fields = listOf("PLANKS" to "Lnet/minecraft/tags/TagKey;"),
                    methods = listOf("create" to "(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/tags/TagKey;"),
                ),
                "net.minecraft.tags.EntityTypeTags" to classBytes(
                    "net.minecraft.tags.EntityTypeTags",
                    methods = listOf("create" to "(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/tags/TagKey;"),
                ),
                "net.minecraft.tags.FluidTags" to classBytes(
                    "net.minecraft.tags.FluidTags",
                    methods = listOf("create" to "(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/tags/TagKey;"),
                ),
                "net.minecraft.world.entity.EntityType" to classBytes(
                    "net.minecraft.world.entity.EntityType",
                    methods = listOf("is" to "(Lnet/minecraft/tags/TagKey;)Z"),
                ),
                "net.minecraft.world.entity.projectile.Arrow" to classBytes(
                    "net.minecraft.world.entity.projectile.Arrow",
                    superFqn = "net.minecraft.world.entity.Entity",
                ),
                "net.minecraft.world.level.material.FluidState" to classBytes(
                    "net.minecraft.world.level.material.FluidState",
                    methods = listOf("is" to "(Lnet/minecraft/tags/TagKey;)Z"),
                ),
                "net.minecraft.world.level.biome.Biome" to classBytes("net.minecraft.world.level.biome.Biome"),
                "net.minecraftforge.fml.event.config.ModConfigEvent" to classBytes("net.minecraftforge.fml.event.config.ModConfigEvent"),
                "net.minecraftforge.fml.event.config.ModConfigEvent\$Loading" to classBytes("net.minecraftforge.fml.event.config.ModConfigEvent\$Loading"),
                "net.minecraftforge.fml.event.config.ModConfigEvent\$Reloading" to classBytes("net.minecraftforge.fml.event.config.ModConfigEvent\$Reloading"),
                "net.minecraftforge.fml.Logging" to classBytes(
                    "net.minecraftforge.fml.Logging",
                    fields = listOf("FORGEMOD" to "Ljava/lang/Object;"),
                ),
                "net.minecraft.world.level.block.Block" to classBytes(
                    "net.minecraft.world.level.block.Block",
                    superFqn = "net.minecraft.world.level.block.state.BlockBehaviour",
                    interfaces = listOf("net.minecraftforge.common.extensions.IForgeBlock"),
                    fields = listOf("UPDATE_ALL" to "I"),
                    methods = listOf("fallOn" to ("(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;" +
                        "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;F)V")),
                ),
                "net.minecraft.world.level.block.HorizontalDirectionalBlock" to classBytes(
                    "net.minecraft.world.level.block.HorizontalDirectionalBlock",
                    superFqn = "net.minecraft.world.level.block.Block",
                    fields = listOf("FACING" to "Lnet/minecraft/world/level/block/state/properties/DirectionProperty;"),
                ),
                "net.minecraft.world.level.block.state.StateHolder" to classBytes(
                    "net.minecraft.world.level.block.state.StateHolder",
                    methods = listOf("getValue" to "(Ljava/lang/Object;)Ljava/lang/Comparable;"),
                ),
                "net.minecraft.world.level.block.state.BlockState" to classBytes(
                    "net.minecraft.world.level.block.state.BlockState",
                    superFqn = "net.minecraft.world.level.block.state.StateHolder",
                    interfaces = listOf("net.minecraftforge.common.extensions.IForgeBlockState"),
                ),
                "net.minecraft.world.level.block.state.properties.DirectionProperty" to classBytes("net.minecraft.world.level.block.state.properties.DirectionProperty"),
                "net.minecraft.core.Direction" to classBytes(
                    "net.minecraft.core.Direction",
                    methods = listOf("toYRot" to "()F"),
                ),
                "net.minecraft.world.item.DyeColor" to classBytes(
                    "net.minecraft.world.item.DyeColor",
                    methods = listOf(
                        "values" to "()[Lnet/minecraft/world/item/DyeColor;",
                        "getName" to "()Ljava/lang/String;",
                    ),
                ),
                "net.minecraft.world.InteractionHand" to classBytes("net.minecraft.world.InteractionHand"),
                "net.minecraft.world.item.ItemStack" to classBytes(
                    "net.minecraft.world.item.ItemStack",
                    methods = listOf(
                        "hurtAndBreak" to "(ILnet/minecraft/world/entity/LivingEntity;Ljava/util/function/Consumer;)V",
                        "getItem" to "()Lnet/minecraft/world/item/Item;",
                        "is" to "(Lnet/minecraft/tags/TagKey;)Z",
                    ),
                ),
                "net.minecraft.world.item.Item" to classBytes(
                    "net.minecraft.world.item.Item",
                    fields = listOf("MAX_BAR_WIDTH" to "I"),
                    methods = listOf(
                        "isBarVisible" to "(Lnet/minecraft/world/item/ItemStack;)Z",
                        "getBarWidth" to "(Lnet/minecraft/world/item/ItemStack;)I",
                        "getBarColor" to "(Lnet/minecraft/world/item/ItemStack;)I",
                    ),
                ),
                "net.minecraft.world.level.block.state.BlockBehaviour" to classBytes("net.minecraft.world.level.block.state.BlockBehaviour"),
                "net.minecraft.world.level.block.state.BlockBehaviour\$Properties" to classBytes(
                    "net.minecraft.world.level.block.state.BlockBehaviour\$Properties",
                    methods = listOf(
                        "of" to "(Ljava/lang/Object;Lnet/minecraft/world/item/DyeColor;)Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;",
                        "dynamicShape" to "()Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;",
                    ),
                ),
                "net.minecraft.client.resources.model.BakedModel" to classBytes(
                    "net.minecraft.client.resources.model.BakedModel",
                    isInterface = true,
                    interfaces = listOf("net.minecraftforge.client.extensions.IForgeBakedModel"),
                ),
                "net.minecraft.world.level.block.state.BlockBehaviour\$StatePredicate" to classBytes("net.minecraft.world.level.block.state.BlockBehaviour\$StatePredicate", isInterface = true),
                "net.minecraft.client.gui.components.Button\$OnPress" to classBytes("net.minecraft.client.gui.components.Button\$OnPress", isInterface = true),
                "net.minecraft.client.resources.language.I18n" to classBytes(
                    "net.minecraft.client.resources.language.I18n",
                    methods = listOf("get" to "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;"),
                    varargMethods = setOf("get"),
                ),
                "net.minecraft.nbt.CompoundTag" to classBytes("net.minecraft.nbt.CompoundTag", interfaces = listOf("net.minecraft.nbt.Tag")),
                "net.minecraft.nbt.Tag" to classBytes(
                    "net.minecraft.nbt.Tag",
                    isInterface = true,
                    fields = listOf("TAG_COMPOUND" to "B", "TAG_FLOAT" to "B", "TAG_LONG" to "B"),
                    constants = mapOf("TAG_COMPOUND" to 10, "TAG_FLOAT" to 5, "TAG_LONG" to 4),
                ),
                "net.minecraft.Util" to classBytes("net.minecraft.Util", fields = listOf("NIL_UUID" to "Ljava/util/UUID;")),
                "net.minecraft.world.entity.Entity" to classBytes(
                    "net.minecraft.world.entity.Entity",
                    methods = listOf(
                        "getLevel" to "()Lnet/minecraft/world/level/Level;",
                        "discard" to "()V",
                        "getYRot" to "()F",
                        "getXRot" to "()F",
                        "setYRot" to "(F)V",
                        "setXRot" to "(F)V",
                        "isRemoved" to "()Z",
                        "setSharedFlag" to "(IZ)V",
                    ),
                ),
                "net.minecraft.world.entity.LivingEntity" to classBytes(
                    "net.minecraft.world.entity.LivingEntity",
                    superFqn = "net.minecraft.world.entity.Entity",
                    fields = listOf("DATA_EFFECT_COLOR_ID" to "Ljava/lang/Object;"),
                    methods = listOf(
                        "updateFallFlying" to "()V",
                        "broadcastBreakEvent" to "(Lnet/minecraft/world/InteractionHand;)V",
                        "getEquipmentSlotForItem" to "(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/entity/EquipmentSlot;",
                    ),
                ),
                "net.minecraft.world.entity.Mob" to classBytes(
                    "net.minecraft.world.entity.Mob",
                    superFqn = "net.minecraft.world.entity.LivingEntity",
                ),
                "net.minecraft.world.entity.EquipmentSlot" to classBytes("net.minecraft.world.entity.EquipmentSlot"),
                "net.minecraft.world.entity.player.Player" to classBytes(
                    "net.minecraft.world.entity.player.Player",
                    superFqn = "net.minecraft.world.entity.LivingEntity",
                    methods = listOf(
                        "getReachDistance" to "()D",
                        "getAttackRange" to "()D",
                        "getAbilities" to "()Lnet/minecraft/world/entity/player/Abilities;",
                        "getInventory" to "()Ljava/lang/Object;",
                    ),
                ),
                "net.minecraft.client.renderer.entity.EntityRenderer" to classBytes("net.minecraft.client.renderer.entity.EntityRenderer"),
                imcEvent("net/minecraftforge/fml/InterModComms\$IMCMessage"),
                "net.minecraftforge.fml.InterModComms\$IMCMessage" to classBytes(
                    "net.minecraftforge.fml.InterModComms\$IMCMessage",
                    methods = listOf("messageSupplier" to "()Ljava/util/function/Supplier;"),
                    signatures = mapOf("messageSupplier" to "()Ljava/util/function/Supplier<*>;"),
                ),
                "net.minecraft.server.level.ServerPlayer" to classBytes(
                    "net.minecraft.server.level.ServerPlayer",
                    superFqn = "net.minecraft.world.entity.player.Player",
                    methods = listOf("getLevel" to "()Lnet/minecraft/server/level/ServerLevel;"),
                ),
                "net.minecraft.server.level.ServerLevel" to classBytes(
                    "net.minecraft.server.level.ServerLevel",
                    superFqn = "net.minecraft.world.level.Level",
                    methods = listOf(
                        "playSound" to "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FF)V",
                    ),
                ),
                "com.mojang.blaze3d.systems.RenderSystem" to classBytes(
                    "com.mojang.blaze3d.systems.RenderSystem",
                    methods = listOf(
                        "setShaderColor" to "(FFFF)V",
                        "setShaderTexture" to "(ILnet/minecraft/resources/ResourceLocation;)V",
                        "setShader" to "(Ljava/util/function/Supplier;)V",
                    ),
                ),
                "net.minecraft.client.renderer.GameRenderer" to classBytes(
                    "net.minecraft.client.renderer.GameRenderer",
                    methods = listOf(
                        "getPositionTexShader" to "()Ljava/lang/Object;",
                        "getPositionColorShader" to "()Ljava/lang/Object;",
                    ),
                ),
                "net.minecraft.client.renderer.texture.AbstractTexture" to classBytes("net.minecraft.client.renderer.texture.AbstractTexture"),
                "net.minecraft.client.renderer.texture.SimpleTexture" to classBytes(
                    "net.minecraft.client.renderer.texture.SimpleTexture",
                    superFqn = "net.minecraft.client.renderer.texture.AbstractTexture",
                ),
                "net.minecraft.client.renderer.texture.DynamicTexture" to classBytes(
                    "net.minecraft.client.renderer.texture.DynamicTexture",
                    superFqn = "net.minecraft.client.renderer.texture.AbstractTexture",
                ),
                "net.minecraft.client.renderer.texture.TextureManager" to classBytes(
                    "net.minecraft.client.renderer.texture.TextureManager",
                    methods = listOf(
                        "register" to "(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/client/renderer/texture/AbstractTexture;)V",
                        "register" to "(Ljava/lang/String;Lnet/minecraft/client/renderer/texture/DynamicTexture;)Lnet/minecraft/resources/ResourceLocation;",
                    ),
                ),
                "net.minecraft.client.Minecraft" to classBytes(
                    "net.minecraft.client.Minecraft",
                    fields = listOf(
                        "font" to "Lnet/minecraft/client/gui/Font;",
                        "screen" to "Lnet/minecraft/client/gui/screens/Screen;",
                    ),
                    staticMethods = setOf("getInstance"),
                    methods = listOf(
                        "getInstance" to "()Lnet/minecraft/client/Minecraft;",
                        "startAttack" to "()Z",
                        "isWindowActive" to "()Z",
                        "getItemRenderer" to "()Lnet/minecraft/client/renderer/entity/ItemRenderer;",
                    ),
                ),
                "net.minecraftforge.client.event.DrawSelectionEvent" to classBytes(
                    "net.minecraftforge.client.event.DrawSelectionEvent",
                    methods = listOf("getCamera" to "()Lnet/minecraft/client/Camera;"),
                ),
                "net.minecraftforge.client.event.DrawSelectionEvent\$HighlightBlock" to classBytes(
                    "net.minecraftforge.client.event.DrawSelectionEvent\$HighlightBlock",
                    superFqn = "net.minecraftforge.client.event.DrawSelectionEvent",
                ),
                "net.minecraftforge.common.util.LogicalSidedProvider" to classBytes(
                    "net.minecraftforge.common.util.LogicalSidedProvider",
                    signatures = mapOf("get" to "<T:Ljava/lang/Object;>(Ljava/lang/Object;)TT;"),
                    fields = listOf("INSTANCE" to "Lnet/minecraftforge/common/util/LogicalSidedProvider;"),
                    methods = listOf("get" to "(Ljava/lang/Object;)Ljava/lang/Object;"),
                ),
                "net.minecraft.world.phys.Vec3" to classBytes("net.minecraft.world.phys.Vec3", fields = listOf("ZERO" to "Lnet/minecraft/world/phys/Vec3;")),
                "net.minecraft.world.phys.AABB" to classBytes("net.minecraft.world.phys.AABB"),
                "net.minecraft.resources.ResourceLocation" to classBytes("net.minecraft.resources.ResourceLocation"),
                "net.minecraft.data.recipes.ShapedRecipeBuilder" to classBytes(
                    "net.minecraft.data.recipes.ShapedRecipeBuilder",
                    methods = listOf("save" to "(Ljava/util/function/Consumer;Lnet/minecraft/resources/ResourceLocation;)V"),
                ),
                "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket" to classBytes(
                    "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket",
                    methods = listOf("create" to "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/network/protocol/game/ClientboundBlockEntityDataPacket;"),
                ),
                "net.minecraftforge.registries.RegistryObject" to classBytes("net.minecraftforge.registries.RegistryObject"),
                "net.minecraft.world.level.LevelHeightAccessor" to classBytes(
                    "net.minecraft.world.level.LevelHeightAccessor",
                    isInterface = true,
                    methods = listOf(
                        "getMinBuildHeight" to "()I",
                        "isOutsideBuildHeight" to "(Lnet/minecraft/core/BlockPos;)Z",
                    ),
                ),
                "net.minecraft.world.level.BlockGetter" to classBytes(
                    "net.minecraft.world.level.BlockGetter",
                    isInterface = true,
                    interfaces = listOf("net.minecraft.world.level.LevelHeightAccessor"),
                ),
                "net.minecraft.world.level.pathfinder.BlockPathTypes" to classBytes("net.minecraft.world.level.pathfinder.BlockPathTypes"),
                "net.minecraft.world.level.pathfinder.FlyNodeEvaluator" to classBytes(
                    "net.minecraft.world.level.pathfinder.FlyNodeEvaluator",
                    methods = listOf(
                        "getBlockPathType" to "(Lnet/minecraft/world/level/BlockGetter;III)Lnet/minecraft/world/level/pathfinder/BlockPathTypes;",
                    ),
                ),
                "com.example.mod.CustomHelper" to classBytes(
                    "com.example.mod.CustomHelper",
                    methods = listOf("below" to "()V"),
                ),
                "net.minecraft.client.gui.components.Button" to classBytes("net.minecraft.client.gui.components.Button"),
                "net.minecraft.client.gui.components.EditBox" to classBytes(
                    "net.minecraft.client.gui.components.EditBox",
                    methods = listOf("getValue" to "()Ljava/lang/String;"),
                ),
                "net.minecraft.world.level.storage.LevelSummary" to classBytes("net.minecraft.world.level.storage.LevelSummary"),
                "net.minecraft.client.multiplayer.ServerList" to classBytes("net.minecraft.client.multiplayer.ServerList"),
                "net.minecraft.client.multiplayer.ServerData" to classBytes("net.minecraft.client.multiplayer.ServerData"),
                "net.minecraft.client.gui.screens.worldselection.SelectWorldScreen" to classBytes(
                    "net.minecraft.client.gui.screens.worldselection.SelectWorldScreen",
                    superFqn = "net.minecraft.client.gui.screens.Screen",
                    fields = listOf(
                        "deleteButton" to "Lnet/minecraft/client/gui/components/Button;",
                        "searchBox" to "Lnet/minecraft/client/gui/components/EditBox;",
                        "list" to "Lnet/minecraft/client/gui/screens/worldselection/WorldSelectionList;",
                        "onlyIn1182Field" to "I",
                    ),
                    methods = listOf(
                        "onlyIn1182Method" to "()V",
                    ),
                ),
                "net.minecraft.client.gui.screens.worldselection.WorldSelectionList" to classBytes(
                    "net.minecraft.client.gui.screens.worldselection.WorldSelectionList",
                ),
                "net.minecraft.client.gui.screens.worldselection.WorldSelectionList\$WorldListEntry" to classBytes(
                    "net.minecraft.client.gui.screens.worldselection.WorldSelectionList\$WorldListEntry",
                    fields = listOf("summary" to "Lnet/minecraft/world/level/storage/LevelSummary;"),
                ),
                "net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen" to classBytes(
                    "net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen",
                    superFqn = "net.minecraft.client.gui.screens.Screen",
                    fields = listOf(
                        "serverSelectionList" to "Lnet/minecraft/client/gui/screens/multiplayer/ServerSelectionList;",
                        "deleteButton" to "Lnet/minecraft/client/gui/components/Button;",
                    ),
                    methods = listOf(
                        "onSelectedChange" to "()V",
                        "getServers" to "()Lnet/minecraft/client/multiplayer/ServerList;",
                    ),
                ),
                "net.minecraft.client.gui.screens.multiplayer.ServerSelectionList" to classBytes(
                    "net.minecraft.client.gui.screens.multiplayer.ServerSelectionList",
                    fields = listOf(
                        "screen" to "Lnet/minecraft/client/gui/screens/multiplayer/JoinMultiplayerScreen;",
                        "onlineServers" to "Ljava/util/List;",
                    ),
                    methods = listOf(
                        "refreshEntries" to "()V",
                        "updateOnlineServers" to "(Lnet/minecraft/client/multiplayer/ServerList;)V",
                    ),
                ),
                "net.minecraft.client.gui.screens.multiplayer.ServerSelectionList\$OnlineServerEntry" to classBytes(
                    "net.minecraft.client.gui.screens.multiplayer.ServerSelectionList\$OnlineServerEntry",
                    fields = listOf("screen" to "Lnet/minecraft/client/gui/screens/multiplayer/JoinMultiplayerScreen;"),
                    methods = listOf(
                        "<init>" to "(Lnet/minecraft/client/gui/screens/multiplayer/ServerSelectionList;Lnet/minecraft/client/gui/screens/multiplayer/JoinMultiplayerScreen;Lnet/minecraft/client/multiplayer/ServerData;)V",
                        "swap" to "(II)V",
                    ),
                ),
                "net.minecraftforge.client.event.ScreenEvent" to classBytes(
                    "net.minecraftforge.client.event.ScreenEvent",
                    methods = listOf("getScreen" to "()Lnet/minecraft/client/gui/screens/Screen;"),
                ),
                "net.minecraftforge.client.event.ScreenEvent\$InitScreenEvent" to classBytes(
                    "net.minecraftforge.client.event.ScreenEvent\$InitScreenEvent",
                    superFqn = "net.minecraftforge.client.event.ScreenEvent",
                    methods = listOf(
                        "getListenersList" to "()Ljava/util/List;",
                        "addListener" to "(Ljava/lang/Object;)V",
                    ),
                ),
                "net.minecraftforge.client.event.ScreenEvent\$InitScreenEvent\$Post" to classBytes(
                    "net.minecraftforge.client.event.ScreenEvent\$InitScreenEvent\$Post",
                    superFqn = "net.minecraftforge.client.event.ScreenEvent\$InitScreenEvent",
                ),
                "net.minecraftforge.client.event.ScreenEvent\$DrawScreenEvent" to classBytes(
                    "net.minecraftforge.client.event.ScreenEvent\$DrawScreenEvent",
                    superFqn = "net.minecraftforge.client.event.ScreenEvent",
                    methods = listOf(
                        "getPoseStack" to "()Lcom/mojang/blaze3d/vertex/PoseStack;",
                        "getPartialTicks" to "()F",
                    ),
                ),
                "net.minecraftforge.client.event.ScreenEvent\$DrawScreenEvent\$Post" to classBytes(
                    "net.minecraftforge.client.event.ScreenEvent\$DrawScreenEvent\$Post",
                    superFqn = "net.minecraftforge.client.event.ScreenEvent\$DrawScreenEvent",
                ),
                "net.minecraftforge.client.event.RenderGameOverlayEvent" to classBytes(
                    "net.minecraftforge.client.event.RenderGameOverlayEvent",
                    methods = listOf("getMatrixStack" to "()Lcom/mojang/blaze3d/vertex/PoseStack;"),
                ),
                "net.minecraftforge.client.event.RenderGameOverlayEvent\$PreLayer" to classBytes(
                    "net.minecraftforge.client.event.RenderGameOverlayEvent\$PreLayer",
                    superFqn = "net.minecraftforge.client.event.RenderGameOverlayEvent",
                    methods = listOf("getOverlay" to "()Ljava/lang/Object;"),
                ),
                "net.minecraftforge.client.event.RenderGameOverlayEvent\$PostLayer" to classBytes(
                    "net.minecraftforge.client.event.RenderGameOverlayEvent\$PostLayer",
                    superFqn = "net.minecraftforge.client.event.RenderGameOverlayEvent",
                    methods = listOf("getOverlay" to "()Ljava/lang/Object;"),
                ),
                "net.minecraftforge.client.gui.ForgeIngameGui" to classBytes(
                    "net.minecraftforge.client.gui.ForgeIngameGui",
                    fields = listOf(
                        "ARMOR_LEVEL_ELEMENT" to "Ljava/lang/Object;",
                        "FOOD_LEVEL_ELEMENT" to "Ljava/lang/Object;",
                        "PLAYER_HEALTH_ELEMENT" to "Ljava/lang/Object;",
                        "SPYGLASS_ELEMENT" to "Ljava/lang/Object;",
                        "right_height" to "I",
                    ),
                    methods = listOf(
                        "shouldDrawSurvivalElements" to "()Z",
                        "setupOverlayRenderState" to "(ZZ)V",
                    ),
                ),
                "net.minecraftforge.client.gui.OverlayRegistry" to classBytes("net.minecraftforge.client.gui.OverlayRegistry"),
                "net.minecraftforge.client.gui.OverlayRegistry\$OverlayEntry" to classBytes("net.minecraftforge.client.gui.OverlayRegistry\$OverlayEntry"),
                "net.minecraftforge.client.gui.IIngameOverlay" to classBytes("net.minecraftforge.client.gui.IIngameOverlay", isInterface = true),
                "net.minecraft.world.food.FoodData" to classBytes(
                    "net.minecraft.world.food.FoodData",
                    fields = listOf("exhaustionLevel" to "F"),
                ),
                "net.minecraft.client.KeyMapping" to classBytes(
                    "net.minecraft.client.KeyMapping",
                    fields = listOf("defaultKey" to "Ljava/lang/Object;"),
                ),
                "com.mojang.blaze3d.vertex.VertexConsumer" to classBytes("com.mojang.blaze3d.vertex.VertexConsumer", isInterface = true),
                "net.minecraft.world.phys.shapes.VoxelShape" to classBytes("net.minecraft.world.phys.shapes.VoxelShape"),
                "net.minecraft.world.level.LevelAccessor" to classBytes(
                    "net.minecraft.world.level.LevelAccessor",
                    isInterface = true,
                    methods = listOf(
                        "scheduleTick" to "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;I)V",
                        "scheduleTick" to "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/material/Fluid;I)V",
                    ),
                ),
                "net.minecraft.world.level.material.Fluid" to classBytes("net.minecraft.world.level.material.Fluid"),
                "net.minecraft.world.level.material.FlowingFluid" to classBytes(
                    "net.minecraft.world.level.material.FlowingFluid",
                    superFqn = "net.minecraft.world.level.material.Fluid",
                ),
                "net.minecraft.world.level.material.Fluids" to classBytes(
                    "net.minecraft.world.level.material.Fluids",
                    fields = listOf("WATER" to "Lnet/minecraft/world/level/material/FlowingFluid;"),
                ),
                "net.minecraft.client.renderer.LevelRenderer" to classBytes(
                    "net.minecraft.client.renderer.LevelRenderer",
                    methods = listOf("renderShape" to "(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/world/phys/shapes/VoxelShape;DDDFFFF)V"),
                ),
                "net.minecraftforge.client.event.ScreenOpenEvent" to classBytes(
                    "net.minecraftforge.client.event.ScreenOpenEvent",
                    methods = listOf("getScreen" to "()Lnet/minecraft/client/gui/screens/Screen;"),
                ),
                "net.minecraftforge.client.event.FOVModifierEvent" to classBytes("net.minecraftforge.client.event.FOVModifierEvent"),
                "net.minecraft.commands.Commands" to classBytes("net.minecraft.commands.Commands"),
                "net.minecraft.commands.CommandSourceStack" to classBytes(
                    "net.minecraft.commands.CommandSourceStack",
                    methods = listOf("hasPermission" to "(I)Z"),
                ),
                "net.minecraft.world.Container" to classBytes(
                    "net.minecraft.world.Container",
                    isInterface = true,
                    methods = listOf("getItem" to "(I)Lnet/minecraft/world/item/ItemStack;"),
                ),
                "net.minecraftforge.items.ItemStackHandler" to classBytes(
                    "net.minecraftforge.items.ItemStackHandler",
                    methods = listOf("getStackInSlot" to "(I)Lnet/minecraft/world/item/ItemStack;"),
                ),
                "net.minecraft.world.inventory.AbstractContainerMenu" to classBytes(
                    "net.minecraft.world.inventory.AbstractContainerMenu",
                    fields = listOf("slots" to "Ljava/util/List;"),
                    methods = listOf(
                        "broadcastChanges" to "()V",
                        "clearContainer" to "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/Container;)V",
                        "incrementStateId" to "()I",
                    ),
                ),
                "net.minecraft.world.inventory.RecipeBookMenu" to classBytes(
                    "net.minecraft.world.inventory.RecipeBookMenu",
                    superFqn = "net.minecraft.world.inventory.AbstractContainerMenu",
                    methods = listOf(
                        "getResultSlotIndex" to "()I",
                        "shouldMoveToInventory" to "(I)Z",
                    ),
                ),
                "net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket" to classBytes(
                    "net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket",
                    methods = listOf("<init>" to "(IIILnet/minecraft/world/item/ItemStack;)V"),
                ),
                "net.minecraft.client.gui.screens.recipebook.RecipeBookComponent" to classBytes(
                    "net.minecraft.client.gui.screens.recipebook.RecipeBookComponent",
                    methods = listOf(
                        "init" to "(IILnet/minecraft/client/Minecraft;ZLnet/minecraft/world/inventory/RecipeBookMenu;)V",
                        "updateScreenPosition" to "(II)I",
                    ),
                ),
                "net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity" to classBytes(
                    "net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity",
                    superFqn = "net.minecraft.world.level.block.entity.BlockEntity",
                    methods = listOf(
                        "getTotalCookTime" to "()I",
                        "onlyIn1182FurnaceMethod" to "()V",
                    ),
                ),
            ),
        )
        val movedTgt = buildSyntheticJar(
            sdkDir.resolve("target-1165.jar"),
            listOf(
                "net.minecraftforge.fml.VersionChecker" to classBytes("net.minecraftforge.fml.VersionChecker"),
                "net.minecraftforge.fml.VersionChecker\$Status" to classBytes("net.minecraftforge.fml.VersionChecker\$Status"),
                result to classBytes(
                    result,
                    fields = components.map { (name, desc) -> name to if (name == "status") statusDescriptor else desc },
                    finalFields = components.mapTo(mutableSetOf()) { it.first },
                    fieldSignatures = mapOf("changes" to "Ljava/util/Map<Ljava/lang/String;L$changesValue;>;"),
                ),
                "net.minecraft.world.World" to classBytes(
                    "net.minecraft.world.World",
                    fields = listOf("isRemote" to "Z"),
                    methods = listOf(
                        "isOutsideBuildHeight" to "(Lnet/minecraft/util/math/BlockPos;)Z",
                        "playSound" to "(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/util/SoundEvent;Lnet/minecraft/util/SoundCategory;FF)V",
                        "playMovingSound" to "(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/entity/Entity;Lnet/minecraft/util/SoundEvent;Lnet/minecraft/util/SoundCategory;FF)V",
                        "getTileEntity" to "(Lnet/minecraft/util/math/BlockPos;)Lnet/minecraft/tileentity/TileEntity;",
                    ),
                ),
                "net.minecraft.util.SoundEvent" to classBytes("net.minecraft.util.SoundEvent"),
                "net.minecraft.util.SoundCategory" to classBytes("net.minecraft.util.SoundCategory"),
                "net.minecraft.util.text.TextFormatting" to classBytes(
                    "net.minecraft.util.text.TextFormatting",
                    fields = listOf("RED" to "Lnet/minecraft/util/text/TextFormatting;"),
                ),
                "net.minecraft.util.text.Style" to classBytes("net.minecraft.util.text.Style"),
                "net.minecraft.util.text.ITextProperties" to classBytes(
                    "net.minecraft.util.text.ITextProperties",
                    isInterface = true,
                    fields = listOf("field_240651_c_" to "Lnet/minecraft/util/text/ITextProperties;"),
                ),
                "net.minecraft.util.text.ITextComponent" to classBytes(
                    "net.minecraft.util.text.ITextComponent",
                    isInterface = true,
                    interfaces = listOf("net.minecraft.util.text.ITextProperties"),
                    methods = listOf("deepCopy" to "()Lnet/minecraft/util/text/IFormattableTextComponent;"),
                ),
                "net.minecraft.util.text.StringTextComponent" to classBytes(
                    "net.minecraft.util.text.StringTextComponent",
                    interfaces = listOf("net.minecraft.util.text.IFormattableTextComponent"),
                    fields = listOf("EMPTY" to "Lnet/minecraft/util/text/ITextComponent;"),
                ),
                "net.minecraft.util.text.IFormattableTextComponent" to classBytes(
                    "net.minecraft.util.text.IFormattableTextComponent",
                    isInterface = true,
                    interfaces = listOf("net.minecraft.util.text.ITextComponent"),
                    methods = listOf(
                        "mergeStyle" to "(Lnet/minecraft/util/text/TextFormatting;)Lnet/minecraft/util/text/IFormattableTextComponent;",
                        "mergeStyle" to "([Lnet/minecraft/util/text/TextFormatting;)Lnet/minecraft/util/text/IFormattableTextComponent;",
                        "mergeStyle" to "(Lnet/minecraft/util/text/Style;)Lnet/minecraft/util/text/IFormattableTextComponent;",
                        "modifyStyle" to "(Ljava/util/function/UnaryOperator;)Lnet/minecraft/util/text/IFormattableTextComponent;",
                    ),
                ),
                "net.minecraft.util.text.TranslationTextComponent" to classBytes(
                    "net.minecraft.util.text.TranslationTextComponent",
                    interfaces = listOf("net.minecraft.util.text.IFormattableTextComponent"),
                ),
                "com.mojang.blaze3d.matrix.MatrixStack" to classBytes("com.mojang.blaze3d.matrix.MatrixStack"),
                "net.minecraft.util.IReorderingProcessor" to classBytes("net.minecraft.util.IReorderingProcessor", isInterface = true),
                "net.minecraft.client.gui.FontRenderer" to classBytes(
                    "net.minecraft.client.gui.FontRenderer",
                    methods = listOf(
                        "drawString" to "(Lcom/mojang/blaze3d/matrix/MatrixStack;Ljava/lang/String;FFI)I",
                        "drawText" to "(Lcom/mojang/blaze3d/matrix/MatrixStack;Lnet/minecraft/util/text/ITextComponent;FFI)I",
                        "func_238422_b_" to "(Lcom/mojang/blaze3d/matrix/MatrixStack;Lnet/minecraft/util/IReorderingProcessor;FFI)I",
                    ),
                ),
                "net.minecraft.client.gui.screen.Screen" to classBytes(
                    "net.minecraft.client.gui.screen.Screen",
                    methods = listOf("func_243308_b" to "(Lcom/mojang/blaze3d/matrix/MatrixStack;Ljava/util/List;II)V"),
                ),
                "net.minecraft.client.gui.widget.button.Button" to classBytes("net.minecraft.client.gui.widget.button.Button"),
                "net.minecraft.client.gui.widget.TextFieldWidget" to classBytes(
                    "net.minecraft.client.gui.widget.TextFieldWidget",
                    methods = listOf("getText" to "()Ljava/lang/String;"),
                ),
                "net.minecraft.world.storage.WorldSummary" to classBytes("net.minecraft.world.storage.WorldSummary"),
                "net.minecraft.client.multiplayer.ServerList" to classBytes("net.minecraft.client.multiplayer.ServerList"),
                "net.minecraft.client.multiplayer.ServerData" to classBytes("net.minecraft.client.multiplayer.ServerData"),
                "net.minecraft.client.gui.screen.WorldSelectionScreen" to classBytes(
                    "net.minecraft.client.gui.screen.WorldSelectionScreen",
                    superFqn = "net.minecraft.client.gui.screen.Screen",
                    fields = listOf(
                        "deleteButton" to "Lnet/minecraft/client/gui/widget/button/Button;",
                        "searchField" to "Lnet/minecraft/client/gui/widget/TextFieldWidget;",
                        "selectionList" to "Lnet/minecraft/client/gui/screen/WorldSelectionList;",
                    ),
                ),
                "net.minecraft.client.gui.screen.WorldSelectionList" to classBytes("net.minecraft.client.gui.screen.WorldSelectionList"),
                "net.minecraft.client.gui.screen.WorldSelectionList\$Entry" to classBytes(
                    "net.minecraft.client.gui.screen.WorldSelectionList\$Entry",
                    fields = listOf("field_214451_d" to "Lnet/minecraft/world/storage/WorldSummary;"),
                ),
                "net.minecraft.client.gui.screen.MultiplayerScreen" to classBytes(
                    "net.minecraft.client.gui.screen.MultiplayerScreen",
                    superFqn = "net.minecraft.client.gui.screen.Screen",
                    fields = listOf(
                        "serverListSelector" to "Lnet/minecraft/client/gui/screen/ServerSelectionList;",
                        "btnDeleteServer" to "Lnet/minecraft/client/gui/widget/button/Button;",
                    ),
                    methods = listOf(
                        "func_214295_b" to "()V",
                        "getServerList" to "()Lnet/minecraft/client/multiplayer/ServerList;",
                    ),
                ),
                "net.minecraft.client.gui.screen.ServerSelectionList" to classBytes(
                    "net.minecraft.client.gui.screen.ServerSelectionList",
                    fields = listOf(
                        "owner" to "Lnet/minecraft/client/gui/screen/MultiplayerScreen;",
                        "serverListInternet" to "Ljava/util/List;",
                    ),
                    methods = listOf(
                        "setList" to "()V",
                        "updateOnlineServers" to "(Lnet/minecraft/client/multiplayer/ServerList;)V",
                    ),
                ),
                "net.minecraft.client.gui.screen.ServerSelectionList\$NormalEntry" to classBytes(
                    "net.minecraft.client.gui.screen.ServerSelectionList\$NormalEntry",
                    fields = listOf("owner" to "Lnet/minecraft/client/gui/screen/MultiplayerScreen;"),
                    methods = listOf(
                        "<init>" to "(Lnet/minecraft/client/gui/screen/ServerSelectionList;Lnet/minecraft/client/gui/screen/MultiplayerScreen;Lnet/minecraft/client/multiplayer/ServerData;)V",
                        "func_228196_a_" to "(II)V",
                    ),
                ),
                "net.minecraftforge.client.event.GuiScreenEvent" to classBytes(
                    "net.minecraftforge.client.event.GuiScreenEvent",
                    methods = listOf("getGui" to "()Lnet/minecraft/client/gui/screen/Screen;"),
                ),
                "net.minecraftforge.client.event.GuiScreenEvent\$InitGuiEvent" to classBytes(
                    "net.minecraftforge.client.event.GuiScreenEvent\$InitGuiEvent",
                    superFqn = "net.minecraftforge.client.event.GuiScreenEvent",
                    methods = listOf(
                        "getWidgetList" to "()Ljava/util/List;",
                        "addWidget" to "(Ljava/lang/Object;)V",
                    ),
                ),
                "net.minecraftforge.client.event.GuiScreenEvent\$InitGuiEvent\$Post" to classBytes(
                    "net.minecraftforge.client.event.GuiScreenEvent\$InitGuiEvent\$Post",
                    superFqn = "net.minecraftforge.client.event.GuiScreenEvent\$InitGuiEvent",
                ),
                "net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent" to classBytes(
                    "net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent",
                    superFqn = "net.minecraftforge.client.event.GuiScreenEvent",
                    methods = listOf(
                        "getMatrixStack" to "()Lcom/mojang/blaze3d/matrix/MatrixStack;",
                        "getRenderPartialTicks" to "()F",
                    ),
                ),
                "net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent\$Post" to classBytes(
                    "net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent\$Post",
                    superFqn = "net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent",
                ),
                "net.minecraftforge.client.event.RenderGameOverlayEvent" to classBytes(
                    "net.minecraftforge.client.event.RenderGameOverlayEvent",
                    methods = listOf(
                        "getMatrixStack" to "()Lcom/mojang/blaze3d/matrix/MatrixStack;",
                        "getType" to "()Lnet/minecraftforge/client/event/RenderGameOverlayEvent\$ElementType;",
                    ),
                ),
                "net.minecraftforge.client.event.RenderGameOverlayEvent\$Pre" to classBytes(
                    "net.minecraftforge.client.event.RenderGameOverlayEvent\$Pre",
                    superFqn = "net.minecraftforge.client.event.RenderGameOverlayEvent",
                ),
                "net.minecraftforge.client.event.RenderGameOverlayEvent\$Post" to classBytes(
                    "net.minecraftforge.client.event.RenderGameOverlayEvent\$Post",
                    superFqn = "net.minecraftforge.client.event.RenderGameOverlayEvent",
                ),
                "net.minecraftforge.client.event.RenderGameOverlayEvent\$ElementType" to classBytes(
                    "net.minecraftforge.client.event.RenderGameOverlayEvent\$ElementType",
                    fields = listOf(
                        "ARMOR" to "Lnet/minecraftforge/client/event/RenderGameOverlayEvent\$ElementType;",
                        "FOOD" to "Lnet/minecraftforge/client/event/RenderGameOverlayEvent\$ElementType;",
                        "HEALTH" to "Lnet/minecraftforge/client/event/RenderGameOverlayEvent\$ElementType;",
                    ),
                ),
                "net.minecraftforge.common.MinecraftForge" to classBytes("net.minecraftforge.common.MinecraftForge"),
                "net.minecraftforge.client.gui.ForgeIngameGui" to classBytes(
                    "net.minecraftforge.client.gui.ForgeIngameGui",
                    fields = listOf("right_height" to "I"),
                ),
                "net.minecraft.util.FoodStats" to classBytes(
                    "net.minecraft.util.FoodStats",
                    fields = listOf("foodExhaustionLevel" to "F"),
                ),
                "net.minecraft.client.settings.KeyBinding" to classBytes(
                    "net.minecraft.client.settings.KeyBinding",
                    fields = listOf("keyCodeDefault" to "Ljava/lang/Object;"),
                ),
                "com.mojang.blaze3d.vertex.IVertexBuilder" to classBytes("com.mojang.blaze3d.vertex.IVertexBuilder", isInterface = true),
                "net.minecraft.util.math.shapes.VoxelShape" to classBytes("net.minecraft.util.math.shapes.VoxelShape"),
                "net.minecraft.client.renderer.WorldRenderer" to classBytes(
                    "net.minecraft.client.renderer.WorldRenderer",
                    methods = listOf("drawShape" to "(Lcom/mojang/blaze3d/matrix/MatrixStack;Lcom/mojang/blaze3d/vertex/IVertexBuilder;Lnet/minecraft/util/math/shapes/VoxelShape;DDDFFFF)V"),
                ),
                "net.minecraftforge.client.event.GuiOpenEvent" to classBytes(
                    "net.minecraftforge.client.event.GuiOpenEvent",
                    methods = listOf("getGui" to "()Lnet/minecraft/client/gui/screen/Screen;"),
                ),
                "net.minecraftforge.client.event.FOVUpdateEvent" to classBytes("net.minecraftforge.client.event.FOVUpdateEvent"),
                "net.minecraft.command.CommandSource" to classBytes(
                    "net.minecraft.command.CommandSource",
                    methods = listOf("hasPermissionLevel" to "(I)Z"),
                ),
                "net.minecraft.tileentity.AbstractFurnaceTileEntity" to classBytes(
                    "net.minecraft.tileentity.AbstractFurnaceTileEntity",
                    superFqn = "net.minecraft.tileentity.TileEntity",
                    methods = listOf("getCookTime" to "()I"),
                ),
                "net.minecraft.inventory.IInventory" to classBytes(
                    "net.minecraft.inventory.IInventory",
                    isInterface = true,
                    methods = listOf("getStackInSlot" to "(I)Lnet/minecraft/item/ItemStack;"),
                ),
                "net.minecraftforge.items.ItemStackHandler" to classBytes(
                    "net.minecraftforge.items.ItemStackHandler",
                    methods = listOf("getStackInSlot" to "(I)Lnet/minecraft/item/ItemStack;"),
                ),
                "net.minecraft.inventory.container.Container" to classBytes(
                    "net.minecraft.inventory.container.Container",
                    fields = listOf("inventorySlots" to "Ljava/util/List;"),
                    methods = listOf(
                        "detectAndSendChanges" to "()V",
                        "clearContainer" to "(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/world/World;Lnet/minecraft/inventory/IInventory;)V",
                    ),
                ),
                "net.minecraft.inventory.container.RecipeBookContainer" to classBytes(
                    "net.minecraft.inventory.container.RecipeBookContainer",
                    superFqn = "net.minecraft.inventory.container.Container",
                    methods = listOf("getOutputSlot" to "()I"),
                ),
                "net.minecraft.network.play.server.SSetSlotPacket" to classBytes(
                    "net.minecraft.network.play.server.SSetSlotPacket",
                    methods = listOf("<init>" to "(IILnet/minecraft/item/ItemStack;)V"),
                ),
                "net.minecraft.client.gui.recipebook.RecipeBookGui" to classBytes(
                    "net.minecraft.client.gui.recipebook.RecipeBookGui",
                    methods = listOf(
                        "init" to "(IILnet/minecraft/client/Minecraft;ZLnet/minecraft/inventory/container/RecipeBookContainer;)V",
                        "updateScreenPosition" to "(ZII)I",
                        "initSearchBar" to "(Z)V",
                    ),
                ),
                "net.minecraft.command.Commands" to classBytes("net.minecraft.command.Commands"),
                "net.minecraft.client.gui.screen.inventory.ContainerScreen" to classBytes(
                    "net.minecraft.client.gui.screen.inventory.ContainerScreen",
                    superFqn = "net.minecraft.client.gui.screen.Screen",
                    methods = listOf("tick" to "()V"),
                ),
                "net.minecraft.entity.player.PlayerAbilities" to classBytes(
                    "net.minecraft.entity.player.PlayerAbilities",
                    fields = listOf("isCreativeMode" to "Z"),
                ),
                "net.minecraftforge.common.extensions.IForgeTileEntity" to classBytes(
                    "net.minecraftforge.common.extensions.IForgeTileEntity",
                    isInterface = true,
                    methods = listOf("handleUpdateTag" to "(Lnet/minecraft/block/BlockState;Lnet/minecraft/nbt/CompoundNBT;)V"),
                ),
                "net.minecraft.network.IPacket" to classBytes("net.minecraft.network.IPacket", isInterface = true),
                "net.minecraft.client.network.play.IClientPlayNetHandler" to classBytes("net.minecraft.client.network.play.IClientPlayNetHandler", isInterface = true),
                "net.minecraft.util.math.BlockPos" to classBytes(
                    "net.minecraft.util.math.BlockPos",
                    methods = listOf("down" to "()Lnet/minecraft/util/math/BlockPos;"),
                ),
                "net.minecraft.tileentity.TileEntity" to classBytes(
                    "net.minecraft.tileentity.TileEntity",
                    fields = listOf(
                        "world" to "Lnet/minecraft/world/World;",
                        "pos" to "Lnet/minecraft/util/math/BlockPos;",
                    ),
                    methods = listOf(
                        "remove" to "()V",
                        "markDirty" to "()V",
                        "getBlockState" to "()Lnet/minecraft/block/BlockState;",
                        "write" to "(Lnet/minecraft/nbt/CompoundNBT;)Lnet/minecraft/nbt/CompoundNBT;",
                        "read" to "(Lnet/minecraft/block/BlockState;Lnet/minecraft/nbt/CompoundNBT;)V",
                    ),
                ),
                "net.minecraft.tileentity.ITickableTileEntity" to classBytes(
                    "net.minecraft.tileentity.ITickableTileEntity",
                    isInterface = true,
                    methods = listOf("tick" to "()V"),
                ),
                "net.minecraft.block.ContainerBlock" to classBytes(
                    "net.minecraft.block.ContainerBlock",
                    superFqn = "net.minecraft.block.Block",
                ),
                "net.minecraft.tileentity.TileEntityType" to classBytes(
                    "net.minecraft.tileentity.TileEntityType",
                    methods = listOf("isValidBlock" to "(Lnet/minecraft/block/Block;)Z"),
                ),
                "net.minecraft.util.registry.Registry" to classBytes("net.minecraft.util.registry.Registry"),
                "net.minecraft.util.registry.SimpleRegistry" to classBytes(
                    "net.minecraft.util.registry.SimpleRegistry",
                    superFqn = "net.minecraft.util.registry.Registry",
                ),
                "net.minecraft.util.RegistryKey" to classBytes(
                    "net.minecraft.util.RegistryKey",
                    methods = listOf("getLocation" to "()Lnet/minecraft/util/ResourceLocation;"),
                ),
                "net.minecraftforge.registries.GameData" to classBytes("net.minecraftforge.registries.GameData"),
                "net.minecraftforge.fml.network.FMLNetworkConstants" to classBytes(
                    "net.minecraftforge.fml.network.FMLNetworkConstants",
                    fields = listOf("IGNORESERVERONLY" to "Ljava/lang/String;"),
                ),
                "net.minecraft.tileentity.TileEntityType\$Builder" to classBytes(
                    "net.minecraft.tileentity.TileEntityType\$Builder",
                    methods = listOf("create" to "(Ljava/util/function/Supplier;[Lnet/minecraft/block/Block;)Lnet/minecraft/tileentity/TileEntityType\$Builder;"),
                ),
                "net.minecraft.tileentity.SignTileEntity" to classBytes(
                    "net.minecraft.tileentity.SignTileEntity",
                    superFqn = "net.minecraft.tileentity.TileEntity",
                    methods = listOf("<init>" to "()V"),
                ),
                "net.minecraft.block.ITileEntityProvider" to classBytes("net.minecraft.block.ITileEntityProvider", isInterface = true),
                "net.minecraft.world.ITickList" to classBytes(
                    "net.minecraft.world.ITickList",
                    isInterface = true,
                    methods = listOf("scheduleTick" to "(Lnet/minecraft/util/math/BlockPos;Ljava/lang/Object;I)V"),
                ),
                "net.minecraft.world.IWorld" to classBytes(
                    "net.minecraft.world.IWorld",
                    isInterface = true,
                    methods = listOf(
                        "getPendingBlockTicks" to "()Lnet/minecraft/world/ITickList;",
                        "getPendingFluidTicks" to "()Lnet/minecraft/world/ITickList;",
                    ),
                ),
                "net.minecraft.fluid.Fluid" to classBytes(
                    "net.minecraft.fluid.Fluid",
                    methods = listOf("isIn" to "(Lnet/minecraft/tags/ITag;)Z"),
                ),
                "net.minecraft.fluid.FlowingFluid" to classBytes(
                    "net.minecraft.fluid.FlowingFluid",
                    superFqn = "net.minecraft.fluid.Fluid",
                ),
                "net.minecraft.fluid.Fluids" to classBytes(
                    "net.minecraft.fluid.Fluids",
                    fields = listOf("WATER" to "Lnet/minecraft/fluid/FlowingFluid;"),
                ),
                "net.minecraftforge.common.extensions.IForgeBlock" to classBytes(
                    "net.minecraftforge.common.extensions.IForgeBlock",
                    isInterface = true,
                    methods = listOf(
                        "canCreatureSpawn" to "(Lnet/minecraft/block/BlockState;Lnet/minecraft/world/IBlockReader;Lnet/minecraft/util/math/BlockPos;Ljava/lang/Object;Ljava/lang/Object;)Z",
                        "getSlipperiness" to "(Lnet/minecraft/block/BlockState;Lnet/minecraft/world/IBlockReader;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/entity/Entity;)F",
                        "getLightValue" to "(Lnet/minecraft/block/BlockState;Lnet/minecraft/world/IBlockReader;Lnet/minecraft/util/math/BlockPos;)I",
                    ),
                ),
                "net.minecraftforge.common.extensions.IForgeBlockState" to classBytes(
                    "net.minecraftforge.common.extensions.IForgeBlockState",
                    isInterface = true,
                    methods = listOf(
                        "getSlipperiness" to "(Lnet/minecraft/world/IBlockReader;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/entity/Entity;)F",
                        "canConnectRedstone" to "(Lnet/minecraft/world/IBlockReader;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/util/Direction;)Z",
                        "getLightValue" to "(Lnet/minecraft/world/IBlockReader;Lnet/minecraft/util/math/BlockPos;)I",
                        "hasTileEntity" to "()Z",
                    ),
                ),
                "net.minecraftforge.common.extensions.IForgeItem" to classBytes(
                    "net.minecraftforge.common.extensions.IForgeItem",
                    isInterface = true,
                    methods = listOf(
                        "showDurabilityBar" to "(Lnet/minecraft/item/ItemStack;)Z",
                        "getDurabilityForDisplay" to "(Lnet/minecraft/item/ItemStack;)D",
                        "getRGBDurabilityForDisplay" to "(Lnet/minecraft/item/ItemStack;)I",
                    ),
                ),
                "net.minecraftforge.client.extensions.IForgeBakedModel" to classBytes(
                    "net.minecraftforge.client.extensions.IForgeBakedModel",
                    isInterface = true,
                    methods = listOf("getParticleTexture" to "(Ljava/lang/Object;)Ljava/lang/Object;"),
                ),
                "net.minecraftforge.client.MinecraftForgeClient" to classBytes(
                    "net.minecraftforge.client.MinecraftForgeClient",
                    methods = listOf("getRenderLayer" to "()Ljava/lang/Object;"),
                ),
                "net.minecraftforge.registries.ForgeRegistries" to classBytes(
                    "net.minecraftforge.registries.ForgeRegistries",
                    fields = listOf(
                        "TILE_ENTITIES" to "Ljava/lang/Object;",
                        "BLOCKS" to "Ljava/lang/Object;",
                        "ITEMS" to "Ljava/lang/Object;",
                        "ENTITIES" to "Ljava/lang/Object;",
                        "FLUIDS" to "Ljava/lang/Object;",
                    ),
                ),
                "net.minecraft.tags.ITag" to classBytes(
                    "net.minecraft.tags.ITag",
                    isInterface = true,
                    methods = listOf(
                        "contains" to "(Ljava/lang/Object;)Z",
                        "getAllElements" to "()Ljava/util/List;",
                        "getRandomElement" to "(Ljava/util/Random;)Ljava/lang/Object;",
                    ),
                ),
                "net.minecraft.tags.ITag\$INamedTag" to classBytes(
                    "net.minecraft.tags.ITag\$INamedTag",
                    isInterface = true,
                    interfaces = listOf("net.minecraft.tags.ITag"),
                    methods = listOf("getName" to "()Lnet/minecraft/util/ResourceLocation;"),
                ),
                "net.minecraft.tags.BlockTags" to classBytes(
                    "net.minecraft.tags.BlockTags",
                    fields = listOf("LOGS" to "Lnet/minecraft/tags/ITag\$INamedTag;"),
                    methods = listOf(
                        "createOptional" to "(Lnet/minecraft/util/ResourceLocation;)Lnet/minecraft/tags/ITag\$INamedTag;",
                        "makeWrapperTag" to "(Ljava/lang/String;)Lnet/minecraft/tags/ITag\$INamedTag;",
                    ),
                ),
                "net.minecraft.tags.ItemTags" to classBytes(
                    "net.minecraft.tags.ItemTags",
                    fields = listOf("PLANKS" to "Lnet/minecraft/tags/ITag\$INamedTag;"),
                    methods = listOf(
                        "createOptional" to "(Lnet/minecraft/util/ResourceLocation;)Lnet/minecraft/tags/ITag\$INamedTag;",
                        "makeWrapperTag" to "(Ljava/lang/String;)Lnet/minecraft/tags/ITag\$INamedTag;",
                    ),
                ),
                "net.minecraft.tags.EntityTypeTags" to classBytes(
                    "net.minecraft.tags.EntityTypeTags",
                    methods = listOf(
                        "createOptional" to "(Lnet/minecraft/util/ResourceLocation;)Lnet/minecraft/tags/ITag\$INamedTag;",
                        "getTagById" to "(Ljava/lang/String;)Lnet/minecraft/tags/ITag\$INamedTag;",
                    ),
                ),
                "net.minecraft.tags.FluidTags" to classBytes(
                    "net.minecraft.tags.FluidTags",
                    methods = listOf(
                        "createOptional" to "(Lnet/minecraft/util/ResourceLocation;)Lnet/minecraft/tags/ITag\$INamedTag;",
                        "makeWrapperTag" to "(Ljava/lang/String;)Lnet/minecraft/tags/ITag\$INamedTag;",
                    ),
                ),
                "net.minecraft.entity.EntityType" to classBytes(
                    "net.minecraft.entity.EntityType",
                    methods = listOf("isContained" to "(Lnet/minecraft/tags/ITag;)Z"),
                ),
                "net.minecraft.entity.projectile.ArrowEntity" to classBytes(
                    "net.minecraft.entity.projectile.ArrowEntity",
                    superFqn = "net.minecraft.entity.Entity",
                ),
                "net.minecraft.fluid.FluidState" to classBytes(
                    "net.minecraft.fluid.FluidState",
                    methods = listOf("isTagged" to "(Lnet/minecraft/tags/ITag;)Z"),
                ),
                "net.minecraft.block.AbstractBlock\$AbstractBlockState" to classBytes(
                    "net.minecraft.block.AbstractBlock\$AbstractBlockState",
                    methods = listOf("isIn" to "(Lnet/minecraft/tags/ITag;)Z"),
                ),
                "net.minecraftforge.fml.config.ModConfig" to classBytes("net.minecraftforge.fml.config.ModConfig"),
                "net.minecraftforge.fml.config.ModConfig\$ModConfigEvent" to classBytes("net.minecraftforge.fml.config.ModConfig\$ModConfigEvent"),
                "net.minecraftforge.fml.config.ModConfig\$Loading" to classBytes("net.minecraftforge.fml.config.ModConfig\$Loading"),
                "net.minecraftforge.fml.config.ModConfig\$Reloading" to classBytes("net.minecraftforge.fml.config.ModConfig\$Reloading"),
                "net.minecraftforge.fml.Logging" to classBytes("net.minecraftforge.fml.Logging"),
                "org.apache.logging.log4j.MarkerManager" to classBytes("org.apache.logging.log4j.MarkerManager"),
                "javax.annotation.Nonnull" to classBytes("javax.annotation.Nonnull", isInterface = true),
                "javax.annotation.Nullable" to classBytes("javax.annotation.Nullable", isInterface = true),
                "net.minecraft.block.Block" to classBytes(
                    "net.minecraft.block.Block",
                    superFqn = "net.minecraft.block.AbstractBlock",
                    interfaces = listOf("net.minecraftforge.common.extensions.IForgeBlock"),
                    methods = listOf(
                        "isIn" to "(Lnet/minecraft/tags/ITag;)Z",
                        "onFallenUpon" to "(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/entity/Entity;F)V",
                    ),
                ),
                "net.minecraft.block.HorizontalBlock" to classBytes(
                    "net.minecraft.block.HorizontalBlock",
                    superFqn = "net.minecraft.block.Block",
                ),
                "net.minecraft.block.BlockState" to classBytes(
                    "net.minecraft.block.BlockState",
                    superFqn = "net.minecraft.block.AbstractBlock\$AbstractBlockState",
                    interfaces = listOf("net.minecraftforge.common.extensions.IForgeBlockState"),
                ),
                "net.minecraft.block.AbstractBlock" to classBytes("net.minecraft.block.AbstractBlock"),
                "net.minecraft.block.AbstractBlock\$Properties" to classBytes(
                    "net.minecraft.block.AbstractBlock\$Properties",
                    methods = listOf(
                        "create" to "(Ljava/lang/Object;Lnet/minecraft/item/DyeColor;)Lnet/minecraft/block/AbstractBlock\$Properties;",
                        "variableOpacity" to "()Lnet/minecraft/block/AbstractBlock\$Properties;",
                    ),
                ),
                "net.minecraft.util.Direction" to classBytes(
                    "net.minecraft.util.Direction",
                    methods = listOf("getHorizontalAngle" to "()F"),
                ),
                "net.minecraft.item.DyeColor" to classBytes(
                    "net.minecraft.item.DyeColor",
                    methods = listOf("getTranslationKey" to "()Ljava/lang/String;"),
                ),
                "net.minecraft.util.Hand" to classBytes("net.minecraft.util.Hand"),
                "net.minecraft.item.ItemStack" to classBytes(
                    "net.minecraft.item.ItemStack",
                    methods = listOf(
                        "damageItem" to "(ILnet/minecraft/entity/LivingEntity;Ljava/util/function/Consumer;)V",
                        "getItem" to "()Lnet/minecraft/item/Item;",
                    ),
                ),
                "net.minecraft.item.Item" to classBytes(
                    "net.minecraft.item.Item",
                    interfaces = listOf("net.minecraftforge.common.extensions.IForgeItem"),
                    methods = listOf("isIn" to "(Lnet/minecraft/tags/ITag;)Z"),
                ),
                "net.minecraft.client.renderer.model.IBakedModel" to classBytes(
                    "net.minecraft.client.renderer.model.IBakedModel",
                    isInterface = true,
                    interfaces = listOf("net.minecraftforge.client.extensions.IForgeBakedModel"),
                ),
                "net.minecraft.block.AbstractBlock\$IPositionPredicate" to classBytes("net.minecraft.block.AbstractBlock\$IPositionPredicate", isInterface = true),
                "net.minecraft.world.IBlockReader" to classBytes("net.minecraft.world.IBlockReader", isInterface = true),
                "net.minecraft.client.gui.widget.button.Button\$IPressable" to classBytes("net.minecraft.client.gui.widget.button.Button\$IPressable", isInterface = true),
                "net.minecraft.client.resources.I18n" to classBytes(
                    "net.minecraft.client.resources.I18n",
                    methods = listOf("format" to "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;"),
                    staticMethods = setOf("format"),
                    varargMethods = if (targetI18nVarargs) setOf("format") else emptySet(),
                ),
                "net.minecraft.nbt.CompoundNBT" to classBytes("net.minecraft.nbt.CompoundNBT"),
                "net.minecraft.util.Util" to classBytes("net.minecraft.util.Util", fields = listOf("DUMMY_UUID" to "Ljava/util/UUID;")),
                "net.minecraft.entity.Entity" to classBytes(
                    "net.minecraft.entity.Entity",
                    fields = listOf(
                        "world" to "Lnet/minecraft/world/World;",
                        "rotationYaw" to "F",
                        "rotationPitch" to "F",
                        "removed" to "Z",
                    ),
                    methods = listOf(
                        "getEntityWorld" to "()Lnet/minecraft/world/World;",
                        "remove" to "()V",
                        "setFlag" to "(IZ)V",
                    ),
                ),
                "net.minecraft.entity.LivingEntity" to classBytes(
                    "net.minecraft.entity.LivingEntity",
                    superFqn = "net.minecraft.entity.Entity",
                    fields = listOf("POTION_EFFECTS" to "Ljava/lang/Object;"),
                    methods = listOf(
                        "getAttributeValue" to "(Ljava/lang/Object;)D",
                        "sendBreakAnimation" to "(Lnet/minecraft/util/Hand;)V",
                        "updateElytra" to "()V",
                    ),
                ),
                "net.minecraft.entity.MobEntity" to classBytes(
                    "net.minecraft.entity.MobEntity",
                    superFqn = "net.minecraft.entity.LivingEntity",
                    methods = listOf(
                        "getSlotForItemStack" to "(Lnet/minecraft/item/ItemStack;)Lnet/minecraft/inventory/EquipmentSlotType;",
                    ),
                ),
                "net.minecraft.inventory.EquipmentSlotType" to classBytes("net.minecraft.inventory.EquipmentSlotType"),
                "net.minecraft.entity.player.PlayerEntity" to classBytes(
                    "net.minecraft.entity.player.PlayerEntity",
                    superFqn = "net.minecraft.entity.LivingEntity",
                    fields = listOf(
                        "abilities" to "Lnet/minecraft/entity/player/PlayerAbilities;",
                        "inventory" to "Ljava/lang/Object;",
                    ),
                ),
                "net.minecraft.client.renderer.entity.EntityRenderer" to classBytes("net.minecraft.client.renderer.entity.EntityRenderer"),
                "net.minecraft.client.renderer.entity.EntityRendererManager" to classBytes("net.minecraft.client.renderer.entity.EntityRendererManager"),
                "net.minecraftforge.common.ForgeMod" to classBytes(
                    "net.minecraftforge.common.ForgeMod",
                    fields = listOf("REACH_DISTANCE" to "Ljava/lang/Object;"),
                ),
                "net.minecraftforge.fml.ExtensionPoint" to classBytes(
                    "net.minecraftforge.fml.ExtensionPoint",
                    fields = listOf("DISPLAYTEST" to "Ljava/lang/Object;"),
                ),
                imcEvent(imcTargetElement),
                "net.minecraftforge.fml.InterModComms\$IMCMessage" to classBytes(
                    "net.minecraftforge.fml.InterModComms\$IMCMessage",
                    methods = listOf("getMessageSupplier" to "()Ljava/util/function/Supplier;"),
                    signatures = mapOf("getMessageSupplier" to "<T:Ljava/lang/Object;>()Ljava/util/function/Supplier<TT;>;"),
                ),
                "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent" to classBytes("net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent"),
                "net.minecraftforge.fml.client.registry.RenderingRegistry" to classBytes("net.minecraftforge.fml.client.registry.RenderingRegistry"),
                "net.minecraftforge.fml.client.registry.ClientRegistry" to classBytes(
                    "net.minecraftforge.fml.client.registry.ClientRegistry",
                    methods = listOf("bindTileEntityRenderer" to "(Lnet/minecraft/tileentity/TileEntityType;Ljava/util/function/Function;)V"),
                ),
                "net.minecraft.client.renderer.tileentity.TileEntityRenderer" to classBytes(
                    "net.minecraft.client.renderer.tileentity.TileEntityRenderer",
                    methods = listOf(
                        "<init>" to "(Lnet/minecraft/client/renderer/tileentity/TileEntityRendererDispatcher;)V",
                        "isGlobalRenderer" to "(Lnet/minecraft/tileentity/TileEntity;)Z",
                    ),
                ),
                "net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher" to classBytes(
                    "net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher",
                    fields = listOf("fontRenderer" to "Lnet/minecraft/client/gui/FontRenderer;"),
                ),
                "net.minecraft.client.renderer.ItemRenderer" to classBytes(
                    "net.minecraft.client.renderer.ItemRenderer",
                    methods = listOf(
                        "getItemModelWithOverrides" to "(Lnet/minecraft/item/ItemStack;Lnet/minecraft/world/World;Lnet/minecraft/entity/LivingEntity;)Lnet/minecraft/client/renderer/model/IBakedModel;",
                    ),
                ),
                "net.minecraft.client.renderer.ActiveRenderInfo" to classBytes(
                    "net.minecraft.client.renderer.ActiveRenderInfo",
                    methods = listOf("getProjectedView" to "()Lnet/minecraft/util/math/vector/Vector3d;"),
                ),
                "net.minecraft.entity.ai.controller.LookController" to classBytes(
                    "net.minecraft.entity.ai.controller.LookController",
                    fields = listOf("isLooking" to "Z"),
                    methods = listOf("getIsLooking" to "()Z"),
                ),
                "net.minecraft.server.MinecraftServer" to classBytes(
                    "net.minecraft.server.MinecraftServer",
                    fields = listOf("playerDataManager" to "Ljava/lang/Object;"),
                ),
                "net.minecraft.client.gui.DisplayEffectsScreen" to classBytes(
                    "net.minecraft.client.gui.DisplayEffectsScreen",
                    superFqn = "net.minecraft.client.gui.screen.inventory.ContainerScreen",
                    fields = listOf("hasActivePotionEffects" to "Z"),
                ),
                "net.minecraft.particles.ParticleTypes" to classBytes(
                    "net.minecraft.particles.ParticleTypes",
                    fields = listOf("FLAME" to "Ljava/lang/Object;"),
                ),
                "net.minecraftforge.client.event.DrawHighlightEvent" to classBytes(
                    "net.minecraftforge.client.event.DrawHighlightEvent",
                    methods = listOf("getInfo" to "()Lnet/minecraft/client/renderer/ActiveRenderInfo;"),
                ),
                "net.minecraftforge.client.event.DrawHighlightEvent\$HighlightBlock" to classBytes(
                    "net.minecraftforge.client.event.DrawHighlightEvent\$HighlightBlock",
                    superFqn = "net.minecraftforge.client.event.DrawHighlightEvent",
                ),
                "net.minecraftforge.fml.LogicalSidedProvider" to classBytes(
                    "net.minecraftforge.fml.LogicalSidedProvider",
                    fields = listOf("INSTANCE" to "Lnet/minecraftforge/fml/LogicalSidedProvider;"),
                    methods = listOf("get" to "(Ljava/lang/Object;)Ljava/lang/Object;"),
                ),
                "net.minecraft.entity.player.ServerPlayerEntity" to classBytes(
                    "net.minecraft.entity.player.ServerPlayerEntity",
                    superFqn = "net.minecraft.entity.player.PlayerEntity",
                    methods = listOf("getServerWorld" to "()Lnet/minecraft/world/server/ServerWorld;"),
                ),
                "net.minecraft.world.server.ServerWorld" to classBytes(
                    "net.minecraft.world.server.ServerWorld",
                    superFqn = "net.minecraft.world.World",
                    methods = listOf(
                        "playMovingSound" to "(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/entity/Entity;Lnet/minecraft/util/SoundEvent;Lnet/minecraft/util/SoundCategory;FF)V",
                    ),
                ),
                "com.mojang.blaze3d.systems.RenderSystem" to classBytes(
                    "com.mojang.blaze3d.systems.RenderSystem",
                    methods = listOf(
                        "color4f" to "(FFFF)V",
                        "enableTexture" to "()V",
                        "disableTexture" to "()V",
                    ),
                ),
                "net.minecraft.client.renderer.GameRenderer" to classBytes("net.minecraft.client.renderer.GameRenderer"),
                "net.minecraft.client.renderer.texture.Texture" to classBytes("net.minecraft.client.renderer.texture.Texture"),
                "net.minecraft.client.renderer.texture.SimpleTexture" to classBytes(
                    "net.minecraft.client.renderer.texture.SimpleTexture",
                    superFqn = "net.minecraft.client.renderer.texture.Texture",
                ),
                "net.minecraft.client.renderer.texture.DynamicTexture" to classBytes(
                    "net.minecraft.client.renderer.texture.DynamicTexture",
                    superFqn = "net.minecraft.client.renderer.texture.Texture",
                ),
                "net.minecraft.client.renderer.texture.TextureManager" to classBytes(
                    "net.minecraft.client.renderer.texture.TextureManager",
                    methods = listOf(
                        "bindTexture" to "(Lnet/minecraft/util/ResourceLocation;)V",
                        "loadTexture" to "(Lnet/minecraft/util/ResourceLocation;Lnet/minecraft/client/renderer/texture/Texture;)V",
                        "getDynamicTextureLocation" to "(Ljava/lang/String;Lnet/minecraft/client/renderer/texture/DynamicTexture;)Lnet/minecraft/util/ResourceLocation;",
                    ),
                ),
                "net.minecraft.client.Minecraft" to classBytes(
                    "net.minecraft.client.Minecraft",
                    fields = listOf(
                        "fontRenderer" to "Lnet/minecraft/client/gui/FontRenderer;",
                        "currentScreen" to "Lnet/minecraft/client/gui/screen/Screen;",
                    ),
                    staticMethods = setOf("getInstance"),
                    methods = listOf(
                        "getInstance" to "()Lnet/minecraft/client/Minecraft;",
                        "getItemRenderer" to "()Lnet/minecraft/client/renderer/ItemRenderer;",
                        "clickMouse" to "()V",
                        "isGameFocused" to "()Z",
                    ),
                ),
                "net.minecraft.util.math.vector.Vector3d" to classBytes("net.minecraft.util.math.vector.Vector3d", fields = listOf("ZERO" to "Lnet/minecraft/util/math/vector/Vector3d;")),
                "net.minecraft.util.math.AxisAlignedBB" to classBytes("net.minecraft.util.math.AxisAlignedBB"),
                "net.minecraft.util.ResourceLocation" to classBytes("net.minecraft.util.ResourceLocation"),
                "net.minecraft.data.ShapedRecipeBuilder" to classBytes(
                    "net.minecraft.data.ShapedRecipeBuilder",
                    methods = listOf("build" to "(Ljava/util/function/Consumer;Lnet/minecraft/util/ResourceLocation;)V"),
                ),
                "net.minecraft.network.play.server.SUpdateTileEntityPacket" to classBytes("net.minecraft.network.play.server.SUpdateTileEntityPacket"),
                "net.minecraftforge.common.util.Constants\$BlockFlags" to classBytes(
                    "net.minecraftforge.common.util.Constants\$BlockFlags",
                    fields = listOf("DEFAULT" to "I"),
                ),
                "net.minecraftforge.common.util.Constants\$NBT" to classBytes(
                    "net.minecraftforge.common.util.Constants\$NBT",
                    fields = listOf("TAG_COMPOUND" to "I", "TAG_FLOAT" to "I", "TAG_LONG" to "I"),
                    constants = mapOf("TAG_COMPOUND" to 10, "TAG_FLOAT" to 5, "TAG_LONG" to 99),
                ),
                "net.minecraftforge.fml.RegistryObject" to classBytes("net.minecraftforge.fml.RegistryObject"),
            ),
        )
        fun mixinLibrary(side: String, version: String?): String {
            if (version == null) return "[]"
            val file = sdkDir.resolve("$side-runtime.jar")
            val manifest = Manifest()
            manifest.mainAttributes.putValue("Manifest-Version", "1.0")
            manifest.mainAttributes.putValue("Implementation-Version", "$version+test")
            val type = "org.spongepowered.asm.mixin.MixinEnvironment"
            JarOutputStream(Files.newOutputStream(file), manifest).use {
                it.putNextEntry(JarEntry(type.replace('.', '/') + ".class"))
                it.write(classBytes(type))
                it.closeEntry()
            }
            return """[{"path":"${file.fileName}","sha256":"${sha256(file)}"}]"""
        }
        val lockFile = sdkDir.resolve("sdk.json")
        Files.writeString(
            lockFile,
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.18.2-to-forge-1.16.5",
              "source": { "path": "source-1182.jar", "sha256": "${sha256(movedSrc)}" },
              "target": { "path": "target-1165.jar", "sha256": "${sha256(movedTgt)}" },
              "sourceClasspath": ${mixinLibrary("source", mixinVersions?.first)},
              "targetClasspath": ${mixinLibrary("target", mixinVersions?.second)}
            }
            """.trimIndent(),
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.16.5"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        return requireNotNull(SdkPair.resolve(lockFile, ctx))
    }

    @Test
    fun `inherited SDK types and byte constants plus empty and expanded varargs are mapped without changing unrelated users`() {
        val src = Files.createDirectories(tempDir.resolve("src/main/java/demo"))
        val input = src.resolve("Panel.java")
        Files.writeString(input, """
            package demo;
            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.resources.language.I18n;
            import net.minecraft.nbt.CompoundTag;
            class Panel extends Button {
                OnPress handler;
                byte kind = CompoundTag.TAG_FLOAT;
                String empty = I18n.get("key");
                String many = I18n.get("key", 1, 2);
            }
            class Other {
                static final int TAG_FLOAT = 42;
                static String get(String key) { return key; }
                String demo = Other.get("key");
                int unrelated = Other.TAG_FLOAT;
            }
        """.trimIndent())
        val result = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(makeSdkPair())).apply(tempDir)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val out = Files.readString(input)
        assertTrue("Button.IPressable handler" in out, out)
        assertTrue("(byte) net.minecraftforge.common.util.Constants.NBT.TAG_FLOAT" in out, out)
        assertTrue("I18n.format(\"key\")" in out && "I18n.format(\"key\", 1, 2)" in out, out)
        assertTrue("Other.get(\"key\")" in out && "Other.TAG_FLOAT" in out, out)
    }

    @Test
    fun singleExpandedArgumentRequiresVerifiedVarargsAtBothEnds() {
        val file = source("""
            import net.minecraft.client.resources.language.I18n;
            class Example { String one = I18n.get("key", 1); }
        """)
        val before = sha256(file)
        val rejected = migrate(makeSdkPair(targetI18nVarargs = false))
        assertTrue(rejected.errors.any { "unverified varargs signature" in it }, rejected.toString())
        assertEquals(before, sha256(file))
        val accepted = migrate()
        assertEquals(0, accepted.errorCount, accepted.toString())
        assertTrue("I18n.format(\"key\", 1)" in Files.readString(file))
    }

    @Test
    fun primitiveArrayCastRequiresTargetVarargs() {
        val file = source("""
            import net.minecraft.client.resources.language.I18n;
            class Example { String one = I18n.get("key", (int[]) null); }
        """)
        val before = sha256(file)
        val rejected = migrate(makeSdkPair(targetI18nVarargs = false))
        assertTrue(rejected.errors.any { "unverified varargs signature" in it }, rejected.toString())
        assertEquals(before, sha256(file))
        val accepted = migrate()
        assertEquals(0, accepted.errorCount, accepted.toString())
        assertTrue("I18n.format(\"key\", (int[]) null)" in Files.readString(file))
    }

    @Test
    fun unknownSingleArgumentCannotProveDirectArrayCompatibility() {
        val file = source("""
            import net.minecraft.client.resources.language.I18n;
            class Example<T> { String one = I18n.get("key", (T) null); }
        """)
        val before = sha256(file)
        val rejected = migrate(makeSdkPair(targetI18nVarargs = false))
        assertTrue(rejected.errors.any { "unverified varargs signature" in it }, rejected.toString())
        assertEquals(before, sha256(file))
    }

    @Test
    fun directReferenceArrayDoesNotRequireTargetVarargs() {
        val file = source("""
            import net.minecraft.client.resources.language.I18n;
            class Example { String one = I18n.get("key", (Object[]) null); }
        """)
        val result = migrate(makeSdkPair(targetI18nVarargs = false))
        assertEquals(0, result.errorCount, result.toString())
        assertTrue("I18n.format(\"key\", (Object[]) null)" in Files.readString(file))
    }

    @Test
    fun `unequal constants and effectful receivers reject atomically`() {
        val src = Files.createDirectories(tempDir.resolve("src/main/java/demo"))
        val file = src.resolve("Effect.java")
        val original = """
            package demo;
            import net.minecraft.nbt.CompoundTag;
            class Effect {
                CompoundTag next() { return null; }
                int unsafe = next().TAG_FLOAT;
                int conflict = CompoundTag.TAG_LONG;
            }
        """.trimIndent()
        Files.writeString(file, original)
        val result = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(makeSdkPair())).apply(tempDir)
        assertTrue(result.errors.any { "MISSING_TARGET_SDK" in it && "TAG_LONG" in it }, result.errors.toString())
        assertTrue(result.errors.any { "EVALUATION_ORDER_UNSAFE" in it && "TAG_FLOAT" in it }, result.errors.toString())
        assertEquals(original, Files.readString(file))
    }

    @Test
    fun `only an explicitly published unclassified Shadow reobf gets a separate ordinary output`() {
        val pass = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(makeSdkPair()))
        val input = """
            apply plugin: 'com.github.johnrengelman.shadow'
            artifacts {
                archives shadowJar
            }
            jar.finalizedBy('reobfJar')
            shadowJar {
                configurations = [project.configurations.shadow]
                classifier ''
            }
            reobf {
                shadowJar {}
            }
            build.dependsOn shadowJar
            jar {
                manifest { attributes('Example': 'same') }
            }
        """.trimIndent()
        val marker = "tasks.named('jar', Jar).configure { archiveClassifier.convention('dev') }"
        val result = pass.rewriteBuildGradle(input)
        assertTrue(marker in result && "archiveClassifier = ''" in result, result)
        assertEquals(result, pass.rewriteBuildGradle(result))
        for (different in listOf(
            input.replace("com.github.johnrengelman.shadow", "example.other"),
            input.replace("classifier ''", "classifier 'all'"),
            input.replace("archives shadowJar", "archives jar"),
            input.replace("shadowJar {}", "customJar {}"),
            input.replace("jar.finalizedBy('reobfJar')", ""),
            input + "\njar { archiveClassifier = 'plain' }",
            input + "\njar { archiveFileName = 'other.jar' }",
        )) assertFalse(marker in pass.rewriteBuildGradle(different), different)
    }

    @Test
    fun `gradle build, properties, wrapper, mods toml and mixin config backport to 1_16_5`() {
        val ctx = Forge1182BackportSdkContext(makeSdkPair())
        val pass = Forge1182ToForge1165GradleBuildPass(ctx)

        val fg6 = """
            plugins {
                id 'net.minecraftforge.gradle' version '5.1.+'
                id 'org.parchmentmc.librarian.forgegradle' version '1.+'
            }
            java.toolchain.languageVersion = JavaLanguageVersion.of(17)
            minecraft {
                mappings channel: 'parchment', version: '2022.08.07-1.18.2'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.3.0'
            }
            tasks.withType(JavaCompile).configureEach {
                options.release = 17
            }
        """.trimIndent()
        val fgTarget = pass.rewriteBuildGradle(fg6)
        assertTrue("id 'net.minecraftforge.gradle' version '[6.0,6.2)'" in fgTarget, fgTarget)
        assertFalse("parchmentmc" in fgTarget, fgTarget)
        assertFalse("options.release" in fgTarget, fgTarget)
        assertTrue("JavaLanguageVersion.of(8)" in fgTarget, fgTarget)
        assertTrue("mappings channel: 'snapshot', version: '20210309-1.16.5'" in fgTarget, fgTarget)
        assertTrue("net.minecraftforge:forge:1.16.5-36.2.42" in fgTarget, fgTarget)

        val props = pass.rewriteProperties("minecraft_version=1.18.2\nmod_minecraft_version=1.18.2\nmod_loader_version=[40,)\nmod_forge_version=[40.0.1,)\nforge_version=40.3.0\nmapping_channel=official\nmapping_version=1.18.2\nmcVersion=1.18.2\nforgeVersion=40.0.32\njavaVersion=17\n")
        assertTrue("minecraft_version=1.16.5" in props)
        assertTrue("mod_minecraft_version=1.16.5" in props, props)
        assertTrue("mod_loader_version=[36,)" in props, props)
        assertTrue("mod_forge_version=[36,)" in props, props)
        assertTrue("forge_version=36.2.42" in props)
        assertTrue("mapping_channel=snapshot" in props)
        assertTrue("mapping_version=20210309-1.16.5" in props)
        assertTrue("mcVersion=1.16.5" in props, props)
        assertTrue("forgeVersion=36.2.42" in props, props)
        assertTrue("javaVersion=8" in props, props)

        val legacyJarTask = pass.rewriteBuildGradle("task deobfJar(type: Jar) {\n    classifier 'deobf'\n    from sourceSets.main.output\n}\nshadowJar {\n    classifier \"\"\n    relocate 'a', 'b'\n}\n")
        assertTrue("    archiveClassifier = 'deobf'\n    from sourceSets.main.output" in legacyJarTask, legacyJarTask)
        assertTrue("    archiveClassifier = \"\"\n    relocate 'a', 'b'" in legacyJarTask, legacyJarTask)

        val wrapper = pass.rewriteWrapperProperties("distributionUrl=https\\://services.gradle.org/distributions/gradle-7.4.2-bin.zip\n")
        assertTrue("gradle-8.8-bin.zip" in wrapper, wrapper)
        assertTrue("distributionSha256Sum=${Forge1182ToForge1165GradleBuildPass.TARGET_GRADLE_SHA256}" in wrapper, wrapper)

        val toml = """
            loaderVersion="[40,)"
            [[dependencies.demo]]
                modId="forge"
                versionRange="[40,)"
            [[dependencies.demo]]
                modId="minecraft"
                versionRange="[1.18.2,1.19)"
        """.trimIndent()
        val tomlOut = pass.rewriteModsToml(toml)
        assertTrue("""loaderVersion="[36,)"""" in tomlOut, tomlOut)
        assertTrue("""versionRange="[36,)"""" in tomlOut, tomlOut)
        assertTrue("""versionRange="[1.16.5,1.17)"""" in tomlOut, tomlOut)

        val mixinOut = pass.rewriteMixinConfig("""{"compatibilityLevel": "JAVA_17"}""")
        assertEquals("""{"compatibilityLevel": "JAVA_8"}""", mixinOut)
    }

    @Test
    fun `pack mcmeta downgrades format and refuses future versions`() {
        val pass = Forge1182ToForge1165ResourcePass(Forge1182BackportSdkContext(makeSdkPair()))
        val (out, err) = pass.rewritePackMcmeta("""{"pack":{"description":"Demo","pack_format":8,"forge:data_pack_format":9}}""")
        assertNull(err)
        assertTrue(""""pack_format": 6""" in out, out)
        assertFalse("forge:data_pack_format" in out, out)

        val (_, futureErr) = pass.rewritePackMcmeta("""{"pack":{"description":"Future","pack_format":15}}""")
        assertNotNull(futureErr)
    }

    @Test
    fun `resource pass refuses 1_17_1_18 vanilla ids and negative world height`() {
        val project = tempDir.resolve("res-refuse")
        val dataDir = project.resolve("src/main/resources/data/demo/worldgen/noise_settings")
        Files.createDirectories(dataDir)
        Files.writeString(dataDir.resolve("overworld.json"), """{"min_y": -64, "block": "minecraft:deepslate"}""")
        val pass = Forge1182ToForge1165ResourcePass(Forge1182BackportSdkContext(makeSdkPair()))
        val result = pass.analyze(project)
        assertTrue(result.errors.any { "minecraft:deepslate" in it }, result.errors.toString())
        assertTrue(result.errors.any { "min_y=-64" in it }, result.errors.toString())
    }

    @Test
    fun `mappings exclude ambiguous and semantic classes and map unique entries`() {
        val mappings = Forge1182ToForge1165Mappings.INSTANCE
        assertEquals("net.minecraft.world.World", mappings.mapClassName("net.minecraft.world.level.Level"))
        assertEquals("net.minecraft.util.math.BlockPos", mappings.mapClassName("net.minecraft.core.BlockPos"))
        assertEquals("net.minecraftforge.fml.RegistryObject", mappings.mapClassName("net.minecraftforge.registries.RegistryObject"))

        assertNull(mappings.mapClassName("net.minecraft.client.gui.components.AbstractWidget"))
        assertNotNull(mappings.classExclusion("net.minecraft.client.gui.components.AbstractWidget"))
        assertNull(mappings.mapClassName("net.minecraft.server.packs.resources.ReloadableResourceManager"))
        assertNull(mappings.mapClassName("net.minecraft.world.level.block.entity.BlockEntityTicker"))
        assertNull(mappings.mapClassName("net.minecraft.tags.TagKey"))
    }

    @Test
    fun `typed ast pass migrates unique references and preserves unrelated symbols`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-ok")
        val javaDir = project.resolve("src/main/java/com/example/mod")
        Files.createDirectories(javaDir)
        val file = javaDir.resolve("ExampleMod.java")
        Files.writeString(
            file,
            """
            package com.example.mod;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraftforge.registries.RegistryObject;

            public class ExampleMod {
                public void use(Level level, BlockPos pos, BlockEntity be, CustomHelper helper) {
                    boolean client = level.isClientSide;
                    BlockPos below = pos.below();
                    be.setRemoved();
                    helper.below();
                    String msg = ${"\"\"\""}
                        hello
                        world${"\"\"\""};
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val out = Files.readString(file)
        assertTrue("import net.minecraft.util.math.BlockPos;" in out, out)
        assertTrue("import net.minecraft.world.World;" in out, out)
        assertTrue("import net.minecraft.tileentity.TileEntity;" in out, out)
        assertTrue("import net.minecraftforge.fml.RegistryObject;" in out, out)
        assertTrue("World level" in out, out)
        assertTrue("level.isRemote" in out, out)
        assertTrue("pos.down()" in out, out)
        assertTrue("be.remove()" in out, out)
        assertTrue("helper.below();" in out, "Unrelated symbol must remain untouched:\n$out")
        assertFalse("\"\"\"" in out, "Text block should be downleveled:\n$out")
    }

    @Test
    fun `typed ast pass refuses non-lossless java 17 syntax, ambiguous mappings, and 1_17_1_18 features`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-refuse")
        val javaDir = project.resolve("src/main/java/com/example/refuse")
        Files.createDirectories(javaDir)
        Files.writeString(
            javaDir.resolve("RefusedMod.java"),
            """
            package com.example.refuse;

            import net.minecraft.client.gui.components.AbstractWidget;
            import net.minecraft.world.level.LevelHeightAccessor;
            import net.minecraft.world.level.block.entity.BlockEntityTicker;
            import net.minecraft.world.level.pathfinder.FlyNodeEvaluator;

            public sealed class RefusedMod permits RefusedSub {
                public record CompactPair(int x, int y) {
                    public CompactPair {
                        if (x < 0) throw new IllegalArgumentException();
                    }
                }
                public int check(Object o, LevelHeightAccessor h, FlyNodeEvaluator eval) {
                    boolean b = (o instanceof String s) || o == null;
                    int val = 1 + switch (o.hashCode()) {
                        case 1 -> 10;
                        default -> h.getMinBuildHeight();
                    };
                    eval.getBlockPathType(null, 0, 0, 0);
                    return b ? val : 0;
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.analyze(project)
        assertTrue(result.errors.any { "compact constructor" in it }, result.errors.toString())
        assertTrue(result.errors.any { "sealed" in it }, result.errors.toString())
        assertTrue(result.errors.any { "pattern-matching instanceof" in it }, result.errors.toString())
        assertTrue(result.errors.any { "switch expression" in it }, result.errors.toString())
        assertTrue(result.errors.any { "AbstractWidget" in it }, result.errors.toString())
        assertTrue(result.errors.any { "BlockEntityTicker" in it }, result.errors.toString())
        assertTrue(result.errors.any { "getMinBuildHeight" in it }, result.errors.toString())
        assertTrue(result.errors.any { "getBlockPathType" in it }, result.errors.toString())
    }

    @Test
    fun `java 8 downleveler handles clean records, pattern instanceof, switches, foreach var, srg-only methods, serverplayer and rendersystem`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-java8-dl")
        val javaDir = project.resolve("src/main/java/com/example/dl")
        Files.createDirectories(javaDir)
        val file = javaDir.resolve("PacketRecord.java")
        Files.writeString(
            file,
            """
            package com.example.dl;

            import com.mojang.blaze3d.systems.RenderSystem;
            import java.util.List;
            import net.minecraft.core.BlockPos;
            import net.minecraft.data.recipes.ShapedRecipeBuilder;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;

            public record PacketRecord(boolean flag, BlockPos pos) {
                private static Object fetch() { return null; }

                public static int demo(ServerPlayer player, Object x, List<BlockPos> list, ShapedRecipeBuilder b, ResourceLocation id) {
                    ServerLevel srv = player.getLevel();
                    b.save(null, id);
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                    RenderSystem.setShaderTexture(0, id);
                    for (var p : list) {
                        BlockPos below = p.below();
                        if (below == null) continue;
                    }
                    if (x instanceof String s && !s.isEmpty()) {
                        int k = s.length();
                        switch (k) {
                            case 1, 2 -> k += 1;
                            default -> k = 0;
                        }
                    }
                    if (fetch() instanceof BlockPos bp) {
                        BlockPos d = bp.below();
                        if (d == null) return 0;
                    }
                    if (!(x instanceof String guardStr)) {
                        return -1;
                    }
                    return switch (guardStr.length()) {
                        case 1 -> 10;
                        default -> srv != null ? 20 : 30;
                    };
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val out = Files.readString(file)
        assertTrue("public final class PacketRecord" in out, out)
        assertTrue("private final boolean flag;" in out, out)
        assertTrue("private final BlockPos pos;" in out, out)
        assertTrue("public PacketRecord(boolean flag, BlockPos pos)" in out, out)
        assertTrue("public BlockPos pos()" in out, out)
        assertTrue("ServerWorld srv = player.getServerWorld();" in out, out)
        assertTrue("b.build(null, id);" in out, out)
        assertTrue("RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);" in out, out)
        assertTrue("Minecraft.getInstance().getTextureManager().bindTexture(id);" in out, out)
        assertTrue("for (BlockPos p : list)" in out, out)
        assertTrue("final Object __mpInst0 = fetch();" in out, out)
        assertTrue("if (__mpInst0 instanceof BlockPos)" in out, out)
        assertTrue("BlockPos bp = (BlockPos) __mpInst0;" in out, out)
        assertTrue("String guardStr = (String) x;" in out, out)
        assertTrue("case 1:" in out && "case 2:" in out, out)
        assertTrue("return 10;" in out, out)
        assertFalse("record PacketRecord" in out, out)
        assertFalse("->" in out, out)
    }

    @Test
    fun `validation pass catches stale 1_18_2 mojang imports`() {
        val project = tempDir.resolve("mod-stale")
        val javaDir = project.resolve("src/main/java/com/example/stale")
        Files.createDirectories(javaDir)
        Files.writeString(
            javaDir.resolve("Stale.java"),
            "package com.example.stale;\nimport net.minecraft.world.level.Level;\npublic class Stale {}\n",
        )
        val pass = Forge1182ToForge1165ValidationPass(Forge1182BackportSdkContext(makeSdkPair()))
        val result = pass.analyze(project)
        assertEquals(1, result.errors.size, result.errors.toString())
        assertTrue("net.minecraft.world.level.Level" in result.errors.first())
    }

    @Test
    fun `semantic backport handles block entities, overrides, inherited members, logging, constants, nested types and java8 stdlib`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-semantic")
        val javaDir = project.resolve("src/main/java/com/example/sem")
        Files.createDirectories(javaDir)

        val beFile = javaDir.resolve("DemoBlockEntity.java")
        Files.writeString(
            beFile,
            """
            package com.example.sem;

            import com.mojang.logging.LogUtils;
            import java.nio.file.Path;
            import java.util.List;
            import java.util.Optional;
            import java.util.function.Function;
            import java.util.stream.Stream;
            import net.minecraft.Util;
            import net.minecraft.core.BlockPos;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.nbt.Tag;
            import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.*;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.block.state.BlockState;
            import org.slf4j.Logger;

            public class DemoBlockEntity extends BlockEntity {
                private static final Logger LOGGER = LogUtils.getLogger();

                public DemoBlockEntity(BlockPos pos, BlockState state) {
                    super(null, pos, state);
                }

                @Override
                public void setRemoved() {
                    super.setRemoved();
                    if (level != null && level.isClientSide) {
                        setChanged();
                    }
                }

                @Override
                protected void saveAdditional(CompoundTag tag) {
                    super.saveAdditional(tag);
                }

                @Override
                public void load(CompoundTag tag) {
                    super.load(tag);
                }

                public ClientboundBlockEntityDataPacket makePacket() {
                    return ClientboundBlockEntityDataPacket.create(this);
                }

                public Object helpers(Entity entity, BlockBehaviour.StatePredicate pred, String txt, Optional<String> opt, Stream<String> s) {
                    int flags = Block.UPDATE_ALL;
                    int nbt = Tag.TAG_COMPOUND;
                    Object u = Util.NIL_UUID;
                    Object w = entity.getLevel();
                    Function<BlockPos, BlockPos> fn = BlockPos::below;
                    boolean empty = txt.isBlank() || opt.isEmpty();
                    List<String> items = List.of("a", "b");
                    List<String> collected = s.toList();
                    Path p = Path.of("demo");
                    return empty ? items : (collected != null ? fn : (p != null ? pred : (flags + nbt + u.hashCode() + w.hashCode())));
                }
            }
            """.trimIndent(),
        )

        val blockFile = javaDir.resolve("DemoEntityBlock.java")
        Files.writeString(
            blockFile,
            """
            package com.example.sem;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.EntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public class DemoEntityBlock extends Block implements EntityBlock {
                @Override
                public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
                    return new DemoBlockEntity(pos, state);
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")

        val beOut = Files.readString(beFile)
        assertTrue("import org.apache.logging.log4j.LogManager;" in beOut, beOut)
        assertTrue("import org.apache.logging.log4j.Logger;" in beOut, beOut)
        assertTrue("import net.minecraft.block.*;" in beOut, beOut)
        assertTrue("LogManager.getLogger()" in beOut, beOut)
        assertTrue("public DemoBlockEntity()" in beOut, beOut)
        assertTrue("super(null);" in beOut, beOut)
        assertTrue("public void remove()" in beOut, beOut)
        assertTrue("super.remove();" in beOut, beOut)
        assertTrue("world != null && world.isRemote" in beOut, beOut)
        assertTrue("markDirty();" in beOut, beOut)
        assertTrue("public CompoundNBT write(CompoundNBT tag)" in beOut, beOut)
        assertTrue("super.write(tag);" in beOut, beOut)
        assertTrue("return tag;" in beOut, beOut)
        assertTrue("public void read(BlockState state, CompoundNBT tag)" in beOut, beOut)
        assertTrue("super.read(state, tag);" in beOut, beOut)
        assertTrue("new SUpdateTileEntityPacket(this.getPos(), -1, this.getUpdateTag())" in beOut, beOut)
        assertTrue("Constants.BlockFlags.DEFAULT" in beOut, beOut)
        assertTrue("Constants.NBT.TAG_COMPOUND" in beOut, beOut)
        assertTrue("Util.DUMMY_UUID" in beOut, beOut)
        assertTrue("entity.getEntityWorld()" in beOut, beOut)
        assertTrue("AbstractBlock.IPositionPredicate" in beOut, beOut)
        assertTrue("BlockPos::down" in beOut, beOut)
        assertTrue(".trim().isEmpty()" in beOut, beOut)
        assertTrue("!opt.isPresent()" in beOut, beOut)
        assertTrue("Collections.unmodifiableList(Arrays.asList(\"a\", \"b\"))" in beOut, beOut)
        assertTrue("Collections.unmodifiableList(s.collect(Collectors.toList()))" in beOut, beOut)
        assertTrue("Paths.get(\"demo\")" in beOut, beOut)

        val blkOut = Files.readString(blockFile)
        assertTrue("implements ITileEntityProvider" in blkOut, blkOut)
        assertTrue("public TileEntity createNewTileEntity(IBlockReader worldIn)" in blkOut, blkOut)
        assertTrue("return new DemoBlockEntity();" in blkOut, blkOut)
    }

    @Test
    fun `semantic backport refuses unsafe packet evaluation order and pos-dependent newBlockEntity`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-sem-refuse")
        val javaDir = project.resolve("src/main/java/com/example/semref")
        Files.createDirectories(javaDir)
        Files.writeString(
            javaDir.resolve("UnsafeBlock.java"),
            """
            package com.example.semref;

            import net.minecraft.core.BlockPos;
            import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.EntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public class UnsafeBlock extends Block implements EntityBlock {
                private BlockEntity lookup() { return null; }

                public ClientboundBlockEntityDataPacket badPacket() {
                    return ClientboundBlockEntityDataPacket.create(lookup());
                }

                @Override
                public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
                    if (pos.getY() < 0) return null;
                    return null;
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.analyze(project)
        assertTrue(result.errors.any { "[EVALUATION_ORDER_UNSAFE]" in it }, result.errors.toString())
        assertTrue(result.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "newBlockEntity" in it }, result.errors.toString())
    }

    @Test
    fun `semantic backport handles entity removal, entity renderers, extension points, imc, player reach, and right-hand pattern instanceof`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m3-rules")
        val javaDir = project.resolve("src/main/java/com/example/m3")
        Files.createDirectories(javaDir)
        val file = javaDir.resolve("M3Demo.java")
        Files.writeString(
            file,
            """
            package com.example.m3;

            import java.util.List;
            import java.util.function.Function;
            import java.util.function.Supplier;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraftforge.client.event.EntityRenderersEvent;
            import net.minecraftforge.fml.IExtensionPoint;
            import net.minecraftforge.fml.IExtensionPoint.DisplayTest;
            import net.minecraftforge.fml.InterModComms;
            import net.minecraftforge.fml.ModLoadingContext;

            public class M3Demo extends Entity {
                private static Object lookup() { return null; }

                public void setup(Player player, List<? extends String> names) {
                    discard();
                    double r = Math.max(player.getReachDistance(), player.getAttackRange());
                    for (var s : names) {
                        if (r > 0 && lookup() instanceof String str) {
                            if (str.equals(s)) return;
                        }
                    }
                    ModLoadingContext.get().registerExtensionPoint(DisplayTest.class, () -> new IExtensionPoint.DisplayTest(() -> "ANY", (a, b) -> true));
                    Function<InterModComms.IMCMessage, Supplier<?>> f = InterModComms.IMCMessage::messageSupplier;
                    if (f == null) return;
                }

                @Override
                public void remove(RemovalReason reason) {
                    super.remove(reason);
                }

                public static void onReg(EntityRenderersEvent.RegisterRenderers event) {
                    event.registerEntityRenderer(null, DemoRenderer::new);
                }

                public static class DemoRenderer extends EntityRenderer<M3Demo> {
                    protected DemoRenderer(EntityRendererProvider.Context ctx) {
                        super(ctx);
                    }
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val out = Files.readString(file)
        assertTrue("remove();" in out, out)
        assertTrue("public void remove()" in out, out)
        assertTrue("super.remove();" in out, out)
        assertTrue("player.getAttributeValue(ForgeMod.REACH_DISTANCE.get())" in out, out)
        assertTrue("(player.isCreative() ? 5.0D : 3.0D)" in out, out)
        assertTrue("for (String s : names)" in out, out)
        assertTrue("final Object __mpInst0 = lookup();" in out, out)
        assertTrue("ExtensionPoint.DISPLAYTEST" in out, out)
        assertTrue("Pair.of(" in out, out)
        assertTrue("InterModComms.IMCMessage::getMessageSupplier" in out, out)
        assertTrue("FMLClientSetupEvent event" in out, out)
        assertTrue("RenderingRegistry.registerEntityRenderingHandler" in out, out)
        assertTrue("EntityRendererManager ctx" in out, out)
        assertFalse("IExtensionPoint" in out, out)
        assertFalse("EntityRenderersEvent" in out, out)
        assertFalse("EntityRendererProvider" in out, out)
    }

    @Test
    fun `semantic backport refuses reason-inspecting remove and ctx-using entity renderer`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m3-refuse")
        val javaDir = project.resolve("src/main/java/com/example/m3ref")
        Files.createDirectories(javaDir)
        Files.writeString(
            javaDir.resolve("RefuseM3.java"),
            """
            package com.example.m3ref;

            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.world.entity.Entity;

            public class RefuseM3 extends Entity {
                @Override
                public void remove(RemovalReason reason) {
                    super.remove(reason);
                    if (reason != null) return;
                }

                public static class BadRenderer extends EntityRenderer<RefuseM3> {
                    protected BadRenderer(EntityRendererProvider.Context ctx) {
                        super(ctx);
                        ctx.toString();
                    }
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.analyze(project)
        assertTrue(result.errors.any { "RemovalReason" in it && "[NON_LOSSLESS_FEATURE]" in it }, result.errors.toString())
        assertTrue(result.errors.any { "EntityRendererProvider.Context" in it && "[NON_LOSSLESS_FEATURE]" in it }, result.errors.toString())
    }

    @Test
    fun `item durability bar backport transforms Item overrides and leaves non-Item classes untouched`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m4-durability")
        val javaDir = project.resolve("src/main/java/com/example/m4dur")
        Files.createDirectories(javaDir)
        val itemFile = javaDir.resolve("GaugeItem.java")
        Files.writeString(
            itemFile,
            """
            package com.example.m4dur;

            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;

            public class GaugeItem extends Item {
                @Override
                public boolean isBarVisible(ItemStack stack) {
                    return true;
                }

                @Override
                public int getBarWidth(ItemStack stack) {
                    return Math.min(MAX_BAR_WIDTH, Item.MAX_BAR_WIDTH);
                }

                @Override
                public int getBarColor(ItemStack stack) {
                    return 0x00FF00;
                }
            }
            """.trimIndent(),
        )
        val unrelatedFile = javaDir.resolve("UnrelatedBar.java")
        Files.writeString(
            unrelatedFile,
            """
            package com.example.m4dur;

            import net.minecraft.world.item.ItemStack;

            public class UnrelatedBar {
                public boolean isBarVisible(ItemStack stack) { return false; }
                public int getBarWidth(ItemStack stack) { return 5; }
                public int getBarColor(ItemStack stack) { return 0; }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val itemOut = Files.readString(itemFile)
        assertTrue("public boolean showDurabilityBar(ItemStack stack)" in itemOut, itemOut)
        assertTrue("public int getRGBDurabilityForDisplay(ItemStack stack)" in itemOut, itemOut)
        assertTrue("public double getDurabilityForDisplay(ItemStack stack)" in itemOut, itemOut)
        assertTrue("1.0D - (this.mpGetBarWidth1182(stack) / 13.0D)" in itemOut, itemOut)
        assertTrue("Math.min(13, 13)" in itemOut, itemOut)
        assertFalse("MAX_BAR_WIDTH" in itemOut, itemOut)

        val unrelOut = Files.readString(unrelatedFile)
        assertTrue("public boolean isBarVisible(ItemStack stack)" in unrelOut, unrelOut)
        assertTrue("public int getBarWidth(ItemStack stack)" in unrelOut, unrelOut)
        assertTrue("public int getBarColor(ItemStack stack)" in unrelOut, unrelOut)
    }

    @Test
    fun `forge extension methods, inherited Block Properties, lambda inference, reparented ModConfigEvent, Logging FORGEMOD, and JetBrains NotNull backport cleanly`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m4-forge-apis")
        val javaDir = project.resolve("src/main/java/com/example/m4api")
        Files.createDirectories(javaDir)
        val blockFile = javaDir.resolve("LiftBlock.java")
        Files.writeString(
            blockFile,
            """
            package com.example.m4api;

            import java.util.Arrays;
            import java.util.EnumMap;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.DyeColor;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.HorizontalDirectionalBlock;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraftforge.client.MinecraftForgeClient;
            import net.minecraftforge.registries.ForgeRegistries;
            import org.jetbrains.annotations.NotNull;
            import javax.annotation.Nonnull;

            public class LiftBlock extends HorizontalDirectionalBlock {
                private static final EnumMap<DyeColor, String> MAP = new EnumMap<>(DyeColor.class);

                public static Object makeProps(Object mat, DyeColor color) {
                    Arrays.stream(DyeColor.values()).forEach(c -> MAP.put(c, c.getName()));
                    MAP.forEach((c, v) -> c.getName());
                    Object reg = ForgeRegistries.BLOCK_ENTITIES;
                    Object layer = MinecraftForgeClient.getRenderType();
                    return Block.Properties.of(mat, color).dynamicShape();
                }

                @Override
                public boolean isValidSpawn(@NotNull BlockState state, BlockGetter world, BlockPos pos, Object type, Object et) {
                    return super.isValidSpawn(state, world, pos, type, et);
                }

                @Override
                public float getFriction(BlockState state, BlockGetter world, BlockPos pos, Entity e) {
                    return state.getFriction(world, pos, e) + super.getFriction(state, world, pos, e);
                }

                @Override
                public int getLightEmission(BlockState state, BlockGetter world, BlockPos pos) {
                    boolean rs = state.canRedstoneConnectTo(world, pos, Direction.NORTH);
                    return rs ? state.getLightEmission(world, pos) : super.getLightEmission(state, world, pos);
                }

                public float checkFacing(BlockState state, BlockEntityType<?> bet) {
                    boolean ok = bet.isValid(state);
                    return ok ? state.getValue(LiftBlock.FACING).toYRot() : 0.0F;
                }
            }
            """.trimIndent(),
        )
        val cfgFile = javaDir.resolve("ModConfig.java")
        Files.writeString(
            cfgFile,
            """
            package com.example.m4api;

            import net.minecraftforge.fml.event.config.ModConfigEvent;
            import static net.minecraftforge.fml.Logging.FORGEMOD;

            public class ModConfig {
                public static void onLoad(ModConfigEvent.Loading e) {
                    Object m = FORGEMOD;
                    if (m == null) return;
                }

                public static void onReload(ModConfigEvent.Reloading e) {}
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")

        val blkOut = Files.readString(blockFile)
        assertFalse("org.jetbrains.annotations" in blkOut, blkOut)
        assertTrue("@Nonnull BlockState state" in blkOut, blkOut)
        assertTrue("Block.Properties.create(mat, color).variableOpacity()" in blkOut, blkOut)
        assertTrue("ForgeRegistries.TILE_ENTITIES" in blkOut, blkOut)
        assertTrue("MinecraftForgeClient.getRenderLayer()" in blkOut, blkOut)
        assertTrue("public boolean canCreatureSpawn(" in blkOut, blkOut)
        assertTrue("super.canCreatureSpawn(" in blkOut, blkOut)
        assertTrue("public float getSlipperiness(" in blkOut, blkOut)
        assertTrue("state.getSlipperiness(" in blkOut, blkOut)
        assertTrue("super.getSlipperiness(" in blkOut, blkOut)
        assertTrue("public int getLightValue(" in blkOut, blkOut)
        assertTrue("state.canConnectRedstone(" in blkOut, blkOut)
        assertTrue("state.getLightValue(" in blkOut, blkOut)
        assertTrue("super.getLightValue(" in blkOut, blkOut)
        assertTrue("bet.isValidBlock(state.getBlock())" in blkOut, blkOut)
        assertTrue("state.getValue(LiftBlock.FACING).getHorizontalAngle()" in blkOut, blkOut)
        assertTrue("c.getTranslationKey()" in blkOut, blkOut)
        assertFalse("c.getName()" in blkOut, blkOut)

        val cfgOut = Files.readString(cfgFile)
        assertTrue("net.minecraftforge.fml.config.ModConfig.Loading e" in cfgOut, cfgOut)
        assertTrue("net.minecraftforge.fml.config.ModConfig.Reloading e" in cfgOut, cfgOut)
        assertTrue("MarkerManager.getMarker(\"FORGEMOD\")" in cfgOut, cfgOut)
        assertTrue("import org.apache.logging.log4j.MarkerManager;" in cfgOut, cfgOut)
        assertFalse("Logging.FORGEMOD" in cfgOut, cfgOut)
    }

    @Test
    fun `overload disambiguation, block entity networking, entity field getters, build height predicate, and non-utf8 resource safety work cleanly`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m5-features")
        val javaDir = project.resolve("src/main/java/com/example/m5")
        val langDir = project.resolve("src/main/resources/assets/m5/lang")
        Files.createDirectories(javaDir)
        Files.createDirectories(langDir)
        // Non-UTF-8 byte sequence in lang JSON must NOT throw MalformedInputException
        Files.write(langDir.resolve("en_us.json"), byteArrayOf('{'.code.toByte(), '"'.code.toByte(), 'a'.code.toByte(), '"'.code.toByte(), ':'.code.toByte(), '"'.code.toByte(), 0xE2.toByte(), '"'.code.toByte(), '}'.code.toByte()))

        val netFile = javaDir.resolve("M5Net.java")
        Files.writeString(
            netFile,
            """
            package com.example.m5;

            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.ChatFormatting;
            import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
            import net.minecraft.core.BlockPos;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.chat.Component;
            import net.minecraft.network.chat.TranslatableComponent;
            import net.minecraft.network.protocol.Packet;
            import net.minecraft.network.protocol.game.ClientGamePacketListener;
            import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public class M5Net extends BlockEntity {
                public M5Net(BlockPos pos, BlockState state) { super(null, pos, state); }

                @Override
                public void handleUpdateTag(CompoundTag tag) {
                    super.handleUpdateTag(tag);
                }

                public void onData(CompoundTag tag) {
                    handleUpdateTag(tag);
                }

                public CompoundTag getUpdateTag() {
                    return saveWithId();
                }

                @Override
                public Packet<ClientGamePacketListener> getUpdatePacket() {
                    return ClientboundBlockEntityDataPacket.create(this, tile -> getUpdateTag());
                }

                public static boolean check(ServerPlayer player, BlockPos pos, SoundEvent snd, SoundSource cat, BlockGetter getter, BlockState st) {
                    ServerLevel srv = player.getLevel();
                    srv.playSound(null, pos, snd, cat, 1.0F, 1.0F);
                    srv.playSound(null, (Entity) player, snd, cat, 1.0F, 1.0F);
                    BlockEntity be = player.getLevel().getBlockEntity(pos);
                    Component msg = new TranslatableComponent("m5.msg").withStyle(ChatFormatting.RED);
                    Component modMsg = new TranslatableComponent("m5.msg").withStyle(s -> s);
                    float y = player.getYRot() + player.getXRot();
                    player.setYRot(0.0F);
                    boolean creative = player.getAbilities().instabuild;
                    boolean gone = player.isRemoved();
                    boolean out = getter.isOutsideBuildHeight(pos);
                    return be != null && msg != null && modMsg != null && y >= 0 && creative && !gone && !out && st.hasBlockEntity();
                }

                public static class M5Screen extends AbstractContainerScreen {
                    @Override
                    public void containerTick() {
                        super.containerTick();
                    }

                    public void drawLabels(PoseStack ps) {
                        font.draw(ps, title, 8.0F, 8.0F, 14737632);
                        font.draw(ps, "hello", 8.0F, 18.0F, 14737632);
                    }
                }
            }
            """.trimIndent(),
        )

        val resPass = Forge1182ToForge1165ResourcePass(Forge1182BackportSdkContext(pair))
        val resResult = resPass.analyze(project)
        assertTrue(resResult.errors.isEmpty(), "Non-UTF-8 lang file should not fail: ${resResult.errors}")

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val out = Files.readString(netFile)
        assertTrue("public void handleUpdateTag(BlockState state, CompoundNBT tag)" in out, out)
        assertTrue("super.handleUpdateTag(state, tag);" in out, out)
        assertTrue("handleUpdateTag(getBlockState(), tag);" in out, out)
        assertTrue("return write(new CompoundNBT());" in out, out)
        assertTrue("public SUpdateTileEntityPacket getUpdatePacket()" in out, out)
        assertTrue("new SUpdateTileEntityPacket(this.getPos(), -1, getUpdateTag())" in out, out)
        assertTrue("srv.playSound(null, pos, snd, cat, 1.0F, 1.0F);" in out, out)
        assertTrue("srv.playMovingSound(null, (Entity) player, snd, cat, 1.0F, 1.0F);" in out, out)
        assertTrue("player.getServerWorld().getTileEntity(pos)" in out, out)
        assertTrue(".mergeStyle(TextFormatting.RED)" in out, out)
        assertTrue(".modifyStyle(s -> s)" in out, out)
        assertTrue("player.rotationYaw + player.rotationPitch" in out, out)
        assertTrue("player.rotationYaw = 0.0F;" in out, out)
        assertTrue("player.abilities.isCreativeMode" in out, out)
        assertTrue("player.removed" in out, out)
        assertTrue("World.isOutsideBuildHeight(pos)" in out, out)
        assertTrue("st.hasTileEntity()" in out, out)
        assertTrue("public void tick()" in out, out)
        assertTrue("super.tick();" in out, out)
        assertTrue("font.drawText(ps, title, 8.0F, 8.0F, 14737632);" in out, out)
        assertTrue("font.drawString(ps, \"hello\", 8.0F, 18.0F, 14737632);" in out, out)
    }

    @Test
    fun `build height backport refuses side-effecting receiver`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m5-refuse")
        val javaDir = project.resolve("src/main/java/com/example/m5ref")
        Files.createDirectories(javaDir)
        Files.writeString(
            javaDir.resolve("UnsafeHeight.java"),
            """
            package com.example.m5ref;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockGetter;

            public class UnsafeHeight {
                private static BlockGetter fetch() { return null; }
                public static boolean bad(BlockPos pos) {
                    return fetch().isOutsideBuildHeight(pos);
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.analyze(project)
        assertTrue(result.errors.any { "[EVALUATION_ORDER_UNSAFE]" in it && "isOutsideBuildHeight" in it }, result.errors.toString())
    }

    @Test
    fun `concrete BlockEntity subclass with 2-arg super(pos, state) backports to 0-arg SignTileEntity constructor`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m6-sign-be")
        val javaDir = project.resolve("src/main/java/com/example/m6sign")
        Files.createDirectories(javaDir)
        val beFile = javaDir.resolve("CustomSignBE.java")
        Files.writeString(
            beFile,
            """
            package com.example.m6sign;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.entity.SignBlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public class CustomSignBE extends SignBlockEntity {
                public CustomSignBE(BlockPos pos, BlockState state) {
                    super(pos, state);
                }
            }
            """.trimIndent(),
        )
        val blkFile = javaDir.resolve("CustomSignBlock.java")
        Files.writeString(
            blkFile,
            """
            package com.example.m6sign;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.EntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public class CustomSignBlock extends Block implements EntityBlock {
                @Override
                public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
                    return new CustomSignBE(pos, state);
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val beOut = Files.readString(beFile)
        assertTrue("public class CustomSignBE extends SignTileEntity" in beOut, beOut)
        assertTrue("public CustomSignBE()" in beOut, beOut)
        assertTrue("super();" in beOut, beOut)
        val blkOut = Files.readString(blkFile)
        assertTrue("public TileEntity createNewTileEntity(IBlockReader worldIn)" in blkOut, blkOut)
        assertTrue("return new CustomSignBE();" in blkOut, blkOut)
    }

    @Test
    fun `round-trip helpers, EntityRenderers, DisplayTest IGNORESERVERONLY, return instanceof and, combined forge_version, and 1_17 model and overlay refusals work cleanly`() {
        val pair = makeSdkPair()
        val gradlePass = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(pair))
        val props = gradlePass.rewriteProperties("mc_version=1.18\nmc_version_range=[1.18,1.19)\nforge_version=1.18-38.0.8\nforge_version_range=[38,)\n")
        assertTrue("mc_version=1.16.5" in props, props)
        assertTrue("mc_version_range=[1.16.5,1.17)" in props, props)
        assertTrue("forge_version=1.16.5-36.2.42" in props, props)
        val build = gradlePass.rewriteBuildGradle("dependencies {\n    classpath group: 'org.parchmentmc', name: 'librarian', version: '1.+'\n}\n")
        assertFalse("parchmentmc" in build, build)

        val project = tempDir.resolve("mod-m6-rt")
        val javaDir = project.resolve("src/main/java/com/example/m6rt")
        Files.createDirectories(javaDir)
        val file = javaDir.resolve("RoundTripDemo.java")
        Files.writeString(
            file,
            """
            package com.example.m6rt;

            import net.minecraft.client.renderer.entity.EntityRenderers;
            import net.minecraft.core.MappedRegistry;
            import net.minecraft.core.Registry;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraftforge.fml.IExtensionPoint;
            import net.minecraftforge.fml.ModLoadingContext;
            import net.minecraftforge.registries.GameData;

            public class RoundTripDemo {
                private final int id;
                public RoundTripDemo(int id) { this.id = id; }

                public static <V, T extends V> T reg(Registry<V> registry, ResourceKey<V> key, T value, Block b1, Block b2, Block b3) {
                    GameData.unfreezeData();
                    if (registry instanceof MappedRegistry<?> mapped) {
                        mapped.unfreeze();
                    }
                    BlockEntityType.Builder.of(null, b1, b2, b3);
                    EntityRenderers.register(null, null);
                    ModLoadingContext.get().registerExtensionPoint(IExtensionPoint.DisplayTest.class, () -> new IExtensionPoint.DisplayTest(() -> IExtensionPoint.DisplayTest.IGNORESERVERONLY, (a, b) -> true));
                    return Registry.register(registry, key, value);
                }

                @Override
                public boolean equals(Object obj) {
                    return obj instanceof RoundTripDemo other && other.id == this.id;
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val out = Files.readString(file)
        assertFalse("unfreezeData" in out, out)
        assertFalse("unfreeze()" in out, out)
        assertFalse("MappedRegistry" in out, out)
        assertTrue("TileEntityType.Builder.create(null, b1, b2, b3);" in out, out)
        assertTrue("RenderingRegistry.registerEntityRenderingHandler(null, null);" in out, out)
        assertTrue("FMLNetworkConstants.IGNORESERVERONLY" in out, out)
        assertTrue("Registry.register(registry, key.getLocation(), value);" in out, out)
        assertTrue("if (!(obj instanceof RoundTripDemo))" in out, out)
        assertTrue("RoundTripDemo other = (RoundTripDemo) obj;" in out, out)
        assertTrue("return other.id == this.id;" in out, out)

        // Negative test: 1.17+ ModelLayerLocation and CycleButton must refuse at port time
        val refuseProj = tempDir.resolve("mod-m6-refuse")
        val refDir = refuseProj.resolve("src/main/java/com/example/m6ref")
        Files.createDirectories(refDir)
        Files.writeString(
            refDir.resolve("Unsupported117Render.java"),
            """
            package com.example.m6ref;
            import net.minecraft.client.model.geom.ModelLayerLocation;
            import net.minecraft.client.gui.components.CycleButton;
            public class Unsupported117Render {}
            """.trimIndent(),
        )
        val refRes = pass.analyze(refuseProj)
        assertTrue(refRes.errors.any { "ModelLayerLocation" in it && "[NON_LOSSLESS_FEATURE]" in it }, refRes.errors.toString())
        assertTrue(refRes.errors.any { "CycleButton" in it && "[NON_LOSSLESS_FEATURE]" in it }, refRes.errors.toString())
    }

    @Test
    fun `paired-SDK Mixin Accessor Shadow Inject At and Invoker backport cleanly`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m7-mixin-ok")
        val javaDir = project.resolve("src/main/java/com/example/m7mixin")
        Files.createDirectories(javaDir)

        val wsAcc = javaDir.resolve("WorldSelectionScreenAccessor.java")
        Files.writeString(
            wsAcc,
            """
            package com.example.m7mixin;

            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.components.EditBox;
            import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
            import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;

            @Mixin(SelectWorldScreen.class)
            public interface WorldSelectionScreenAccessor {
                @Accessor
                Button getDeleteButton();

                @Accessor
                EditBox getSearchBox();

                @Accessor
                WorldSelectionList getList();
            }
            """.trimIndent(),
        )

        val entryAcc = javaDir.resolve("WorldEntryAccessor.java")
        Files.writeString(
            entryAcc,
            """
            package com.example.m7mixin;

            import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
            import net.minecraft.world.level.storage.LevelSummary;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;

            @Mixin(WorldSelectionList.WorldListEntry.class)
            public interface WorldEntryAccessor {
                @Accessor(value = "summary")
                LevelSummary getWorldSummary();
            }
            """.trimIndent(),
        )

        val mpMixin = javaDir.resolve("MultiplayerScreenMixin.java")
        Files.writeString(
            mpMixin,
            """
            package com.example.m7mixin;

            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
            import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

            @Mixin(JoinMultiplayerScreen.class)
            public class MultiplayerScreenMixin {
                @Shadow
                protected ServerSelectionList serverSelectionList;
                @Shadow
                private Button deleteButton;

                @Inject(at = @At("TAIL"), method = "onSelectedChange()V")
                private void onSelect(CallbackInfo ci) {
                    Object local = this.serverSelectionList;
                    Object btn = deleteButton;
                }
            }
            """.trimIndent(),
        )

        val sslMixin = javaDir.resolve("ServerSelectionListMixin.java")
        Files.writeString(
            sslMixin,
            """
            package com.example.m7mixin;

            import java.util.List;
            import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
            import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
            import net.minecraft.client.multiplayer.ServerList;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

            @Mixin(ServerSelectionList.class)
            public abstract class ServerSelectionListMixin {
                @Shadow
                private JoinMultiplayerScreen screen;
                @Shadow
                private List<ServerSelectionList.OnlineServerEntry> onlineServers;
                @Shadow
                abstract void refreshEntries();

                @Inject(
                    at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/multiplayer/ServerSelectionList;refreshEntries()V"),
                    method = "updateOnlineServers(Lnet/minecraft/client/multiplayer/ServerList;)V"
                )
                private void onUpdate(ServerList list, CallbackInfo ci) {
                    this.onlineServers.clear();
                    this.screen.getServers();
                    this.refreshEntries();
                }
            }
            """.trimIndent(),
        )

        val entryInv = javaDir.resolve("ServerEntryInvoker.java")
        Files.writeString(
            entryInv,
            """
            package com.example.m7mixin;

            import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
            import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
            import net.minecraft.client.multiplayer.ServerData;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;

            @Mixin(ServerSelectionList.OnlineServerEntry.class)
            public interface ServerEntryInvoker {
                @Invoker("<init>")
                static ServerSelectionList.OnlineServerEntry createEntry(
                    ServerSelectionList list, JoinMultiplayerScreen screen, ServerData data
                ) {
                    throw new IllegalStateException();
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")

        val wsOut = Files.readString(wsAcc)
        assertTrue("@Mixin(WorldSelectionScreen.class)" in wsOut, wsOut)
        assertTrue("@Accessor(\"searchField\")" in wsOut, wsOut)
        assertTrue("@Accessor(\"selectionList\")" in wsOut, wsOut)
        assertTrue("TextFieldWidget getSearchBox();" in wsOut, wsOut)
        assertFalse("@Accessor(\"deleteButton\")" in wsOut, wsOut)

        val entryOut = Files.readString(entryAcc)
        assertTrue("@Mixin(WorldSelectionList.Entry.class)" in entryOut, entryOut)
        assertTrue("value = \"field_214451_d\"" in entryOut, entryOut)
        assertTrue("WorldSummary getWorldSummary();" in entryOut, entryOut)

        val mpOut = Files.readString(mpMixin)
        assertTrue("@Mixin(MultiplayerScreen.class)" in mpOut, mpOut)
        assertTrue("protected ServerSelectionList serverListSelector;" in mpOut, mpOut)
        assertTrue("private Button btnDeleteServer;" in mpOut, mpOut)
        assertTrue("method = \"func_214295_b()V\"" in mpOut, mpOut)
        assertTrue("this.serverListSelector;" in mpOut, mpOut)
        assertTrue("Object btn = btnDeleteServer;" in mpOut, mpOut)

        val sslOut = Files.readString(sslMixin)
        assertTrue("updateOnlineServers(Lnet/minecraft/client/multiplayer/ServerList;)V" in sslOut, sslOut)
        assertTrue("private MultiplayerScreen owner;" in sslOut, sslOut)
        assertTrue("private List<ServerSelectionList.NormalEntry> serverListInternet;" in sslOut, sslOut)
        assertTrue("abstract void setList();" in sslOut, sslOut)
        assertTrue("Lnet/minecraft/client/gui/screen/ServerSelectionList;setList()V" in sslOut, sslOut)
        assertTrue("this.serverListInternet.clear();" in sslOut, sslOut)
        assertTrue("this.owner.getServerList();" in sslOut, sslOut)
        assertTrue("this.setList();" in sslOut, sslOut)

        val invOut = Files.readString(entryInv)
        assertTrue("@Mixin(ServerSelectionList.NormalEntry.class)" in invOut, invOut)
        assertTrue("static ServerSelectionList.NormalEntry createEntry" in invOut, invOut)
    }

    @Test
    fun `paired-SDK Mixin refuses missing targets and incompatible types fail-closed`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m7-mixin-refuse")
        val javaDir = project.resolve("src/main/java/com/example/m7ref")
        Files.createDirectories(javaDir)

        Files.writeString(
            javaDir.resolve("BadAccessor.java"),
            """
            package com.example.m7ref;

            import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;

            @Mixin(SelectWorldScreen.class)
            public interface BadAccessor {
                @Accessor("onlyIn1182Field")
                int getOnlyIn1182Field();

                @Accessor("searchBox")
                int getWrongTypeSearchBox();
            }
            """.trimIndent(),
        )

        Files.writeString(
            javaDir.resolve("BadMixin.java"),
            """
            package com.example.m7ref;

            import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

            @Mixin(SelectWorldScreen.class)
            public class BadMixin {
                @Shadow
                private int onlyIn1182Field;

                @Inject(at = @At("HEAD"), method = "onlyIn1182Method()V")
                private void onMissing(CallbackInfo ci) {}
            }
            """.trimIndent(),
        )

        Files.writeString(
            javaDir.resolve("BadInvoker.java"),
            """
            package com.example.m7ref;

            import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;

            @Mixin(ServerSelectionList.OnlineServerEntry.class)
            public interface BadInvoker {
                @Invoker("<init>")
                static ServerSelectionList.OnlineServerEntry badCtor(int wrongArity) {
                    throw new IllegalStateException();
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.analyze(project)
        assertTrue(res.errors.any { "onlyIn1182Field" in it && "[MISSING_TARGET_SDK]" in it }, res.errors.toString())
        assertTrue(res.errors.any { "getWrongTypeSearchBox" in it && "[NON_LOSSLESS_FEATURE]" in it }, res.errors.toString())
        assertTrue(res.errors.any { "onlyIn1182Method" in it && "[MISSING_TARGET_SDK]" in it }, res.errors.toString())
        assertTrue(res.errors.any { "BadInvoker" in it && "[MISSING_TARGET_SDK]" in it }, res.errors.toString())
    }

    @Test
    fun `ScreenEvent InitScreenEvent Post DrawScreenEvent and scoped inner constructor backport cleanly`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m7-screen-events")
        val javaDir = project.resolve("src/main/java/com/example/m7screen")
        Files.createDirectories(javaDir)
        val file = javaDir.resolve("ScreenListener.java")
        Files.writeString(
            file,
            """
            package com.example.m7screen;

            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
            import net.minecraft.world.level.storage.LevelSummary;
            import net.minecraftforge.client.event.ScreenEvent;

            public class ScreenListener {
                public void onInit(ScreenEvent.InitScreenEvent.Post evt, WorldSelectionList list, LevelSummary summary) {
                    Screen s = evt.getScreen();
                    evt.getListenersList();
                    WorldSelectionList.WorldListEntry e = list.new WorldListEntry(list, summary);
                }

                public void onDraw(ScreenEvent.DrawScreenEvent.Post evt) {
                    Object stack = evt.getPoseStack();
                    float pt = evt.getPartialTicks();
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val out = Files.readString(file)
        assertTrue("import net.minecraftforge.client.event.GuiScreenEvent;" in out, out)
        assertTrue("GuiScreenEvent.InitGuiEvent.Post evt" in out, out)
        assertTrue("evt.getGui();" in out, out)
        assertTrue("evt.getWidgetList();" in out, out)
        assertTrue("WorldSelectionList.Entry e = list.new Entry(list, summary);" in out, out)
        assertTrue("GuiScreenEvent.DrawScreenEvent.Post evt" in out, out)
        assertTrue("evt.getMatrixStack();" in out, out)
        assertTrue("evt.getRenderPartialTicks();" in out, out)

        // Gradle 8 GString mappings + replaceResources explicit dependsOn + gradle/*.gradle helper archiveClassifier
        val gradlePass = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(pair))
        val darkhaxBuild = gradlePass.rewriteBuildGradle(
            """
            minecraft {
                mappings channel: 'official', version: "${'$'}{minecraft_version}".toString()
            }
            def replaceResources = tasks.register("replaceResources", Copy) {
                it.outputs.upToDateWhen { false }
                it.into "${'$'}buildDir/resources/main/"
            }
            processResources {
                configure { finalizedBy(replaceResources) }
            }
            """.trimIndent(),
        )
        assertTrue("mappings channel: 'snapshot', version: '20210309-1.16.5'" in darkhaxBuild, darkhaxBuild)
        assertFalse("toString()" in darkhaxBuild, darkhaxBuild)
        assertTrue("tasks.withType(Jar).configureEach { dependsOn('replaceResources') }" in darkhaxBuild, darkhaxBuild)
        val helperOut = gradlePass.rewriteGradle8ArchiveProps("task sourcesJar(type: Jar) {\n    classifier = 'sources'\n}\n")
        assertTrue("archiveClassifier = 'sources'" in helperOut, helperOut)

        val fg6Sign = gradlePass.rewriteBuildGradle("import net.minecraftforge.gradle.common.task.SignJar\ninputFile = jar.archivePath\n")
        assertTrue("net.minecraftforge.gradle.common.tasks.SignJar" in fg6Sign, fg6Sign)
        assertTrue("jar.archiveFile.get().asFile" in fg6Sign, fg6Sign)
        val closedBracketToml = gradlePass.rewriteModsToml("modLoader=\"javafml\"\nloaderVersion=\"[40,]\"\n")
        assertTrue("loaderVersion=\"[36,)\"" in closedBracketToml, closedBracketToml)

        // Entity#remove(Entity.RemovalReason.DISCARDED) -> Entity#remove(); non-DISCARDED refused
        val remProj = tempDir.resolve("mod-m7-rem-ok")
        val remDir = remProj.resolve("src/main/java/com/example/m7rem")
        Files.createDirectories(remDir)
        val remFile = remDir.resolve("DiscardCaller.java")
        Files.writeString(
            remFile,
            """
            package com.example.m7rem;
            import net.minecraft.world.entity.Entity;
            public class DiscardCaller {
                public static void clean(Entity e) {
                    e.remove(Entity.RemovalReason.DISCARDED);
                }
            }
            """.trimIndent(),
        )
        val remRes = pass.apply(remProj)
        assertTrue(remRes.errors.isEmpty(), "Unexpected errors: ${remRes.errors}")
        val remOut = Files.readString(remFile)
        assertTrue("e.remove();" in remOut, remOut)
        assertFalse("RemovalReason" in remOut, remOut)

        val badRemProj = tempDir.resolve("mod-m7-rem-bad")
        val badRemDir = badRemProj.resolve("src/main/java/com/example/m7rembad")
        Files.createDirectories(badRemDir)
        Files.writeString(
            badRemDir.resolve("BadRemovalCaller.java"),
            """
            package com.example.m7rembad;
            import net.minecraft.world.entity.Entity;
            public class BadRemovalCaller {
                public static void bad(Entity e) {
                    e.remove(Entity.RemovalReason.CHANGED_DIMENSION);
                }
            }
            """.trimIndent(),
        )
        val badRemRes = pass.analyze(badRemProj)
        assertTrue(badRemRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "CHANGED_DIMENSION" in it }, badRemRes.errors.toString())
    }

    @Test
    fun `dot-separated Mixin At target remaps losslessly and refuses missing dot target`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m8-dot-mixin-ok")
        val javaDir = project.resolve("src/main/java/com/example/m8mixin")
        Files.createDirectories(javaDir)
        val file = javaDir.resolve("MixinLivingEntity.java")
        Files.writeString(
            file,
            """
            package com.example.m8mixin;

            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.ModifyArg;

            @Mixin(LivingEntity.class)
            public class MixinLivingEntity {
                @ModifyArg(
                    at = @At(value = "INVOKE", target = "net/minecraft/world/entity/LivingEntity.setSharedFlag(IZ)V"),
                    method = "updateFallFlying()V"
                )
                private boolean checkFlight(boolean flag) {
                    return flag;
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val out = Files.readString(file)
        assertTrue("method = \"updateElytra()V\"" in out, out)
        assertTrue("target = \"net/minecraft/entity/LivingEntity.setFlag(IZ)V\"" in out, out)

        // Negative: missing dot-format target method must fail closed with [MISSING_TARGET_SDK]
        val badProj = tempDir.resolve("mod-m8-dot-mixin-bad")
        val badDir = badProj.resolve("src/main/java/com/example/m8bad")
        Files.createDirectories(badDir)
        Files.writeString(
            badDir.resolve("BadDotMixin.java"),
            """
            package com.example.m8bad;

            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.ModifyArg;

            @Mixin(LivingEntity.class)
            public class BadDotMixin {
                @ModifyArg(
                    at = @At(value = "INVOKE", target = "net/minecraft/world/entity/LivingEntity.noSuchMethod1182(IZ)V"),
                    method = "updateFallFlying()V"
                )
                private boolean checkFlight(boolean flag) {
                    return flag;
                }
            }
            """.trimIndent(),
        )
        val badRes = pass.analyze(badProj)
        assertTrue(badRes.errors.any { "[MISSING_TARGET_SDK]" in it && "noSuchMethod1182" in it }, badRes.errors.toString())
    }

    @Test
    fun `RenderGameOverlayEvent PreLayer PostLayer and ForgeIngameGui elements backport cleanly and refuse 1_17 overlay elements`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m8-overlay-ok")
        val javaDir = project.resolve("src/main/java/com/example/m8hud")
        Files.createDirectories(javaDir)
        val file = javaDir.resolve("HudOverlayHandler.java")
        Files.writeString(
            file,
            """
            package com.example.m8hud;

            import net.minecraftforge.client.event.RenderGameOverlayEvent;
            import net.minecraftforge.client.gui.ForgeIngameGui;

            public class HudOverlayHandler {
                public void onPre(RenderGameOverlayEvent.PreLayer event) {
                    if (event.getOverlay() == ForgeIngameGui.FOOD_LEVEL_ELEMENT) {
                        int h = ForgeIngameGui.right_height;
                        if (h > 0) return;
                    }
                }

                public void onPost(RenderGameOverlayEvent.PostLayer event) {
                    if (event.getOverlay() == ForgeIngameGui.PLAYER_HEALTH_ELEMENT) {
                        Object stack = event.getMatrixStack();
                        if (stack == null) return;
                    }
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val out = Files.readString(file)
        assertTrue("RenderGameOverlayEvent.Pre event" in out, out)
        assertTrue("RenderGameOverlayEvent.Post event" in out, out)
        assertTrue("event.getType() == RenderGameOverlayEvent.ElementType.FOOD" in out, out)
        assertTrue("event.getType() == RenderGameOverlayEvent.ElementType.HEALTH" in out, out)
        assertTrue("ForgeIngameGui.right_height" in out, out)

        // Negative: 1.17+ ForgeIngameGui.SPYGLASS_ELEMENT must fail closed with [NON_LOSSLESS_FEATURE]
        val badProj = tempDir.resolve("mod-m8-overlay-bad")
        val badDir = badProj.resolve("src/main/java/com/example/m8hudbad")
        Files.createDirectories(badDir)
        Files.writeString(
            badDir.resolve("BadOverlay.java"),
            """
            package com.example.m8hudbad;

            import net.minecraftforge.client.event.RenderGameOverlayEvent;
            import net.minecraftforge.client.gui.ForgeIngameGui;

            public class BadOverlay {
                public void onPre(RenderGameOverlayEvent.PreLayer event) {
                    if (event.getOverlay() == ForgeIngameGui.SPYGLASS_ELEMENT) return;
                }
            }
            """.trimIndent(),
        )
        val badRes = pass.analyze(badProj)
        assertTrue(badRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "SPYGLASS_ELEMENT" in it }, badRes.errors.toString())

        // Lowercase mcversion / forgeversion Gradle property backport
        val gradlePass = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(pair))
        val props = gradlePass.rewriteProperties("mcversion=1.18.2\nforgeversion=40.3.0\n")
        assertTrue("mcversion=1.16.5" in props, props)
        assertTrue("forgeversion=36.2.42" in props, props)
    }

    @Test
    fun `SRG reflection literals and Access Transformer backport losslessly and refuse unmapped SRG IDs`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m8-srg-at-ok")
        val javaDir = project.resolve("src/main/java/com/example/m8srg")
        val metaInf = project.resolve("src/main/resources/META-INF")
        Files.createDirectories(javaDir)
        Files.createDirectories(metaInf)

        val reflFile = javaDir.resolve("FoodReflect.java")
        Files.writeString(
            reflFile,
            """
            package com.example.m8srg;

            import net.minecraft.world.food.FoodData;
            import net.minecraftforge.fml.util.ObfuscationReflectionHelper;

            public class FoodReflect {
                public static String fieldName() {
                    return ObfuscationReflectionHelper.remapName(null, "f_38698_");
                }
                public static Object find() {
                    return ObfuscationReflectionHelper.findField(FoodData.class, "f_38698_");
                }
            }
            """.trimIndent(),
        )
        val atFile = metaInf.resolve("accesstransformer.cfg")
        Files.writeString(
            atFile,
            """
            # Custom access transformers
            public-f net.minecraft.client.KeyMapping f_90814_ # keyCodeDefault
            public net.minecraft.client.renderer.LevelRenderer m_109782_(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/world/phys/shapes/VoxelShape;DDDFFFF)V # drawShape
            """.trimIndent() + "\n",
        )

        val ctx = Forge1182BackportSdkContext(pair)
        val resPass = Forge1182ToForge1165ResourcePass(ctx)
        val resResult = resPass.apply(project)
        assertTrue(resResult.errors.isEmpty(), "Unexpected AT errors: ${resResult.errors}")
        val atOut = Files.readString(atFile)
        assertTrue("public-f net.minecraft.client.settings.KeyBinding field_151472_e # keyCodeDefault" in atOut, atOut)
        assertTrue("public net.minecraft.client.renderer.WorldRenderer func_228445_b_(Lcom/mojang/blaze3d/matrix/MatrixStack;Lcom/mojang/blaze3d/vertex/IVertexBuilder;Lnet/minecraft/util/math/shapes/VoxelShape;DDDFFFF)V # drawShape" in atOut, atOut)

        val apiPass = Forge1182ToForge1165TypedApiPass(ctx)
        val apiResult = apiPass.apply(project)
        assertTrue(apiResult.errors.isEmpty(), "Unexpected SRG reflection errors: ${apiResult.errors}")
        val reflOut = Files.readString(reflFile)
        assertTrue("\"field_75126_c\"" in reflOut, reflOut)
        assertFalse("f_38698_" in reflOut, reflOut)

        // Negative: unmapped 1.18.2 SRG IDs in both Java and AT must fail closed with [MISSING_TARGET_SDK]
        val badProj = tempDir.resolve("mod-m8-srg-at-bad")
        val badJavaDir = badProj.resolve("src/main/java/com/example/m8srgbad")
        val badMetaInf = badProj.resolve("src/main/resources/META-INF")
        Files.createDirectories(badJavaDir)
        Files.createDirectories(badMetaInf)
        Files.writeString(
            badJavaDir.resolve("BadReflect.java"),
            """
            package com.example.m8srgbad;
            public class BadReflect {
                public static final String BAD = "f_999999_";
            }
            """.trimIndent(),
        )
        Files.writeString(
            badMetaInf.resolve("accesstransformer.cfg"),
            "public net.minecraft.client.KeyMapping f_999999_\n",
        )
        assertTrue(apiPass.analyze(badProj).errors.any { "[MISSING_TARGET_SDK]" in it && "f_999999_" in it })
        assertTrue(resPass.analyze(badProj).errors.any { "[MISSING_TARGET_SDK]" in it && "f_999999_" in it })
    }

    @Test
    fun `wildcard Forge event imports, Brigadier requires lambda, and RegisterCapabilitiesEvent refusal work cleanly`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m8-wildcard-ok")
        val javaDir = project.resolve("src/main/java/com/example/m8wc")
        Files.createDirectories(javaDir)
        val file = javaDir.resolve("WildcardClient.java")
        Files.writeString(
            file,
            """
            package com.example.m8wc;

            import net.minecraft.commands.CommandSourceStack;
            import net.minecraftforge.client.event.*;

            public class WildcardClient {
                public void onOpen(ScreenOpenEvent event) {
                    Object s = event.getScreen();
                    if (s == null) return;
                }

                public void onFov(FOVModifierEvent event) {}

                public static void register(Object dispatcher) {
                    Commands.literal("revive").requires(source -> source.hasPermission(2));
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val out = Files.readString(file)
        assertTrue("public void onOpen(GuiOpenEvent event)" in out, out)
        assertTrue("event.getGui()" in out, out)
        assertTrue("public void onFov(FOVUpdateEvent event)" in out, out)
        assertTrue("source.hasPermissionLevel(2)" in out, out)

        // Negative: 1.18.2 RegisterCapabilitiesEvent, CapabilityToken, and Blaze3D ShaderInstance/RegisterShadersEvent must refuse fail-closed
        val badProj = tempDir.resolve("mod-m8-cap-bad")
        val badDir = badProj.resolve("src/main/java/com/example/m8capbad")
        Files.createDirectories(badDir)
        Files.writeString(
            badDir.resolve("Cap1182.java"),
            """
            package com.example.m8capbad;
            import net.minecraft.client.renderer.ShaderInstance;
            import net.minecraftforge.client.event.RegisterShadersEvent;
            import net.minecraftforge.common.capabilities.CapabilityToken;
            import net.minecraftforge.common.capabilities.RegisterCapabilitiesEvent;
            public class Cap1182 {}
            """.trimIndent(),
        )
        val badRes = pass.analyze(badProj)
        assertTrue(badRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "RegisterCapabilitiesEvent" in it }, badRes.errors.toString())
        assertTrue(badRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "CapabilityToken" in it }, badRes.errors.toString())
        assertTrue(badRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "ShaderInstance" in it }, badRes.errors.toString())
        assertTrue(badRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "RegisterShadersEvent" in it }, badRes.errors.toString())

        // src/api/java layout + Player#getInventory() -> player.inventory + full-coordinate forge_version property
        val apiProj = tempDir.resolve("mod-m8-api-layout")
        val mainDir = apiProj.resolve("src/main/java/com/example/m8api")
        val apiDir = apiProj.resolve("src/api/java/com/example/m8api/api")
        Files.createDirectories(mainDir)
        Files.createDirectories(apiDir)
        val apiFile = apiDir.resolve("ApiHook.java")
        Files.writeString(
            apiFile,
            """
            package com.example.m8api.api;
            import net.minecraft.world.entity.player.Player;
            public class ApiHook {
                public static Object inv(Player player) {
                    return player.getInventory();
                }
            }
            """.trimIndent(),
        )
        val apiRes = pass.apply(apiProj)
        assertTrue(apiRes.errors.isEmpty(), "Unexpected src/api/java errors: ${apiRes.errors}")
        val apiOut = Files.readString(apiFile)
        assertTrue("import net.minecraft.entity.player.PlayerEntity;" in apiOut, apiOut)
        assertTrue("return player.inventory;" in apiOut, apiOut)

        val gradlePass = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(pair))
        val fullCoordProps = gradlePass.rewriteProperties("forge_version=net.minecraftforge:forge:1.18.2-40.3.0\nmappingsVersion=1.18.2\n")
        assertTrue("forge_version=net.minecraftforge:forge:1.16.5-36.2.42" in fullCoordProps, fullCoordProps)
        assertTrue("mappingsVersion=20210309-1.16.5" in fullCoordProps, fullCoordProps)
        val posMappings = gradlePass.rewriteBuildGradle("minecraft {\n    mappings 'snapshot', project.properties.mappingsVersion\n}\n")
        assertTrue("mappings channel: 'snapshot', version: '20210309-1.16.5'" in posMappings, posMappings)
    }

    @Test
    fun `Mixin Overwrite remaps losslessly and refuses missing target method, and generic type bounds resolve SDK members`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m8-overwrite-and-generics")
        val javaDir = project.resolve("src/main/java/com/example/m8ov")
        Files.createDirectories(javaDir)

        val mixinFile = javaDir.resolve("MixinLivingOverwrite.java")
        Files.writeString(
            mixinFile,
            """
            package com.example.m8ov;

            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Overwrite;

            @Mixin(LivingEntity.class)
            public class MixinLivingOverwrite {
                @Overwrite
                protected void updateFallFlying() {
                }
            }
            """.trimIndent(),
        )

        val genericFile = javaDir.resolve("GenericContainerHelper.java")
        Files.writeString(
            genericFile,
            """
            package com.example.m8ov;

            import net.minecraft.world.inventory.AbstractContainerMenu;

            public class GenericContainerHelper {
                public <T extends AbstractContainerMenu> int sync(T container) {
                    container.broadcastChanges();
                    return container.slots.size();
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")

        val mixinOut = Files.readString(mixinFile)
        assertTrue("@Mixin(LivingEntity.class)" in mixinOut, mixinOut)
        assertTrue("protected void updateElytra()" in mixinOut, mixinOut)

        val genOut = Files.readString(genericFile)
        assertTrue("public <T extends Container> int sync(T container)" in genOut, genOut)
        assertTrue("container.detectAndSendChanges();" in genOut, genOut)
        assertTrue("return container.inventorySlots.size();" in genOut, genOut)

        // Negative: @Overwrite targeting a method absent in 1.16.5 must fail closed with [MISSING_TARGET_SDK]
        val badProj = tempDir.resolve("mod-m8-overwrite-bad")
        val badDir = badProj.resolve("src/main/java/com/example/m8ovbad")
        Files.createDirectories(badDir)
        Files.writeString(
            badDir.resolve("BadOverwrite.java"),
            """
            package com.example.m8ovbad;

            import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Overwrite;

            @Mixin(SelectWorldScreen.class)
            public class BadOverwrite {
                @Overwrite
                public void onlyIn1182Method() {}
            }
            """.trimIndent(),
        )
        val badRes = pass.analyze(badProj)
        assertTrue(badRes.errors.any { "[MISSING_TARGET_SDK]" in it && "onlyIn1182Method" in it }, badRes.errors.toString())
    }

    @Test
    fun `OverlayRegistry IIngameOverlay and ForgeIngameGui HUD helpers backport cleanly with fail-closed refusals`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m9-overlay-ok")
        val rootDir = project.resolve("src/main/java/com/example/hud")
        val subDir = rootDir.resolve("overlay")
        Files.createDirectories(subDir)

        val setupFile = rootDir.resolve("HudSetup.java")
        Files.writeString(
            setupFile,
            """
            package com.example.hud;

            import com.example.hud.overlay.CustomArmorOverlay;
            import net.minecraftforge.client.gui.ForgeIngameGui;
            import net.minecraftforge.client.gui.OverlayRegistry;

            public class HudSetup {
                public void init() {
                    OverlayRegistry.OverlayEntry entry = OverlayRegistry.getEntry(ForgeIngameGui.ARMOR_LEVEL_ELEMENT);
                    OverlayRegistry.registerOverlayAbove(ForgeIngameGui.ARMOR_LEVEL_ELEMENT, entry.getDisplayName(), CustomArmorOverlay.OVERLAY);
                    OverlayRegistry.enableOverlay(ForgeIngameGui.ARMOR_LEVEL_ELEMENT, false);
                    OverlayRegistry.registerOverlayTop("TopHud", (gui, stack, pt, w, h) -> {
                        if (gui.shouldDrawSurvivalElements()) {
                            gui.setupOverlayRenderState(true, false);
                        }
                    });
                }
            }
            """.trimIndent(),
        )

        val handlerFile = subDir.resolve("CustomArmorOverlay.java")
        Files.writeString(
            handlerFile,
            """
            package com.example.hud.overlay;

            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraftforge.client.gui.ForgeIngameGui;
            import net.minecraftforge.client.gui.IIngameOverlay;

            public class CustomArmorOverlay {
                public static final IIngameOverlay OVERLAY = CustomArmorOverlay::render;

                public static void render(ForgeIngameGui gui, PoseStack stack, float partialTick, int width, int height) {
                    if (gui.shouldDrawSurvivalElements()) {
                        gui.setupOverlayRenderState(true, false);
                    }
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        assertTrue(res.changes.any { it.ruleId == Forge1182OverlayRegistryBackport.RULE_OVERLAY_REGISTRY }, res.changes.toString())

        val setupOut = Files.readString(setupFile)
        assertTrue("ModPorterOverlayBridge.Entry entry = ModPorterOverlayBridge.getEntry(RenderGameOverlayEvent.ElementType.ARMOR);" in setupOut, setupOut)
        assertTrue("ModPorterOverlayBridge.registerOverlayAbove(RenderGameOverlayEvent.ElementType.ARMOR, entry.getDisplayName(), CustomArmorOverlay.OVERLAY);" in setupOut, setupOut)
        assertTrue("ModPorterOverlayBridge.enableOverlay(RenderGameOverlayEvent.ElementType.ARMOR, false);" in setupOut, setupOut)
        assertTrue("ModPorterOverlayBridge.shouldDrawSurvivalElements(gui)" in setupOut, setupOut)
        assertTrue("ModPorterOverlayBridge.setupOverlayRenderState(gui, true, false);" in setupOut, setupOut)
        assertFalse("OverlayRegistry" in setupOut, setupOut)

        val handlerOut = Files.readString(handlerFile)
        assertTrue("import com.example.hud.ModPorterOverlayBridge;" in handlerOut, handlerOut)
        assertTrue("public static final ModPorterOverlayBridge.Overlay OVERLAY = CustomArmorOverlay::render;" in handlerOut, handlerOut)
        assertTrue("ModPorterOverlayBridge.shouldDrawSurvivalElements(gui)" in handlerOut, handlerOut)
        assertFalse("IIngameOverlay" in handlerOut, handlerOut)

        val bridgeFile = rootDir.resolve("ModPorterOverlayBridge.java")
        assertTrue(Files.isRegularFile(bridgeFile), "Expected generated bridge at $bridgeFile")
        val bridgeSrc = Files.readString(bridgeFile)
        assertTrue("package com.example.hud;" in bridgeSrc, bridgeSrc)
        assertTrue("RenderGameOverlayEvent.Pre.class" in bridgeSrc, bridgeSrc)
        assertTrue("DISABLED_ELEMENTS.contains(type)" in bridgeSrc, bridgeSrc)

        // Negative 1: OverlayRegistry.orderedEntries() must fail closed
        val negOrdered = tempDir.resolve("mod-m9-overlay-ordered")
        val negOrdDir = negOrdered.resolve("src/main/java/com/example/hudbad")
        Files.createDirectories(negOrdDir)
        Files.writeString(
            negOrdDir.resolve("BadOrdered.java"),
            """
            package com.example.hudbad;
            import net.minecraftforge.client.gui.OverlayRegistry;
            public class BadOrdered {
                public Object list() { return OverlayRegistry.orderedEntries(); }
            }
            """.trimIndent(),
        )
        val ordRes = pass.analyze(negOrdered)
        assertTrue(ordRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "orderedEntries" in it }, ordRes.errors.toString())

        // Negative 2: Custom non-vanilla IIngameOverlay anchor must fail closed
        val negCustom = tempDir.resolve("mod-m9-overlay-custom")
        val negCustDir = negCustom.resolve("src/main/java/com/example/hudbad2")
        Files.createDirectories(negCustDir)
        Files.writeString(
            negCustDir.resolve("BadAnchor.java"),
            """
            package com.example.hudbad2;
            import net.minecraftforge.client.gui.IIngameOverlay;
            import net.minecraftforge.client.gui.OverlayRegistry;
            public class BadAnchor {
                public void init(IIngameOverlay customAnchor, IIngameOverlay mine) {
                    OverlayRegistry.registerOverlayAbove(customAnchor, "Mine", mine);
                }
            }
            """.trimIndent(),
        )
        val custRes = pass.analyze(negCustom)
        assertTrue(custRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "registerOverlayAbove" in it }, custRes.errors.toString())

        // Negative 3: 1.17+ SPYGLASS_ELEMENT anchor must fail closed
        val negSpyglass = tempDir.resolve("mod-m9-overlay-spyglass")
        val negSpyDir = negSpyglass.resolve("src/main/java/com/example/hudbad3")
        Files.createDirectories(negSpyDir)
        Files.writeString(
            negSpyDir.resolve("BadSpyglass.java"),
            """
            package com.example.hudbad3;
            import net.minecraftforge.client.gui.ForgeIngameGui;
            import net.minecraftforge.client.gui.OverlayRegistry;
            public class BadSpyglass {
                public void init() {
                    OverlayRegistry.enableOverlay(ForgeIngameGui.SPYGLASS_ELEMENT, false);
                }
            }
            """.trimIndent(),
        )
        val spyRes = pass.analyze(negSpyglass)
        assertTrue(spyRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "SPYGLASS_ELEMENT" in it }, spyRes.errors.toString())
    }

    @Test
    fun `Container, RecipeBook, SSetSlotPacket, MobEntity, Blaze3D fixed-function shaders, and override visibility backport cleanly`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m9-container-ok")
        val javaDir = project.resolve("src/main/java/com/example/m9cont")
        Files.createDirectories(javaDir)

        val menuFile = javaDir.resolve("CustomRecipeMenu.java")
        Files.writeString(
            menuFile,
            """
            package com.example.m9cont;

            import net.minecraft.commands.Commands;
            import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
            import net.minecraft.world.Container;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.inventory.AbstractContainerMenu;
            import net.minecraft.world.inventory.RecipeBookMenu;
            import net.minecraft.world.item.ItemStack;

            public abstract class CustomRecipeMenu extends RecipeBookMenu<Container> {
                @Override
                public boolean shouldMoveToInventory(int slotIndex) {
                    return slotIndex != getResultSlotIndex();
                }

                public void finish(Player playerIn, Container inv, AbstractContainerMenu menu, ItemStack stack) {
                    clearContainer(playerIn, inv);
                    ClientboundContainerSetSlotPacket pkt = new ClientboundContainerSetSlotPacket(0, menu.incrementStateId(), 0, stack);
                    EquipmentSlot s1 = Mob.getEquipmentSlotForItem(stack);
                    EquipmentSlot s2 = LivingEntity.getEquipmentSlotForItem(stack);
                    Commands.literal("test").requires(s -> { return s.hasPermission(2); });
                }
            }
            """.trimIndent(),
        )

        val screenFile = javaDir.resolve("CustomRecipeScreen.java")
        Files.writeString(
            screenFile,
            """
            package com.example.m9cont;

            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
            import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
            import net.minecraft.client.renderer.GameRenderer;
            import net.minecraft.world.inventory.RecipeBookMenu;

            public class CustomRecipeScreen extends AbstractContainerScreen {
                private final RecipeBookComponent recipeBook = new RecipeBookComponent();
                private boolean widthTooNarrow;

                public void setup(Minecraft mc, RecipeBookMenu<?> menu) {
                    widthTooNarrow = true;
                    recipeBook.init(100, 100, mc, widthTooNarrow, menu);
                    int left = recipeBook.updateScreenPosition(100, 176);
                    RenderSystem.setShader(GameRenderer::getPositionTexShader);
                    RenderSystem.setShader(GameRenderer::getPositionColorShader);
                }

                @Override
                protected void containerTick() {
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")

        val menuOut = Files.readString(menuFile)
        assertFalse("@Override\n    public boolean shouldMoveToInventory" in menuOut, menuOut)
        assertTrue("return slotIndex != getOutputSlot();" in menuOut, menuOut)
        assertTrue("clearContainer(playerIn, playerIn.world, inv);" in menuOut, menuOut)
        assertTrue("new SSetSlotPacket(0, 0, stack);" in menuOut, menuOut)
        assertTrue("EquipmentSlotType s1 = MobEntity.getSlotForItemStack(stack);" in menuOut, menuOut)
        assertTrue("EquipmentSlotType s2 = MobEntity.getSlotForItemStack(stack);" in menuOut, menuOut)
        assertTrue("return s.hasPermissionLevel(2);" in menuOut, menuOut)

        val screenOut = Files.readString(screenFile)
        assertTrue("recipeBook.updateScreenPosition(widthTooNarrow, 100, 176)" in screenOut, screenOut)
        assertTrue("RenderSystem.enableTexture();" in screenOut, screenOut)
        assertTrue("RenderSystem.disableTexture();" in screenOut, screenOut)
        assertTrue("public void tick()" in screenOut, screenOut)

        // Negatives: custom shouldMoveToInventory, custom setShader lambda, non-stateId packet arg, updateScreenPosition without init
        val badProj = tempDir.resolve("mod-m9-container-bad")
        val badDir = badProj.resolve("src/main/java/com/example/m9bad")
        Files.createDirectories(badDir)
        Files.writeString(
            badDir.resolve("BadContainerCases.java"),
            """
            package com.example.m9bad;

            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
            import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
            import net.minecraft.world.Container;
            import net.minecraft.world.inventory.RecipeBookMenu;
            import net.minecraft.world.item.ItemStack;

            public abstract class BadContainerCases extends RecipeBookMenu<Container> {
                @Override
                public boolean shouldMoveToInventory(int slotIndex) {
                    return slotIndex > 3;
                }

                public void bad(RecipeBookComponent rb, int customState, ItemStack stack) {
                    new ClientboundContainerSetSlotPacket(0, customState, 0, stack);
                    rb.updateScreenPosition(100, 176);
                    RenderSystem.setShader(() -> null);
                }
            }
            """.trimIndent(),
        )
        val badRes = pass.analyze(badProj)
        assertTrue(badRes.errors.any { "shouldMoveToInventory" in it && "[NON_LOSSLESS_FEATURE]" in it }, badRes.errors.toString())
        assertTrue(badRes.errors.any { "ClientboundContainerSetSlotPacket" in it && "[NON_LOSSLESS_FEATURE]" in it }, badRes.errors.toString())
        assertTrue(badRes.errors.any { "updateScreenPosition" in it && "[NON_LOSSLESS_FEATURE]" in it }, badRes.errors.toString())
        assertTrue(badRes.errors.any { "setShader" in it && "[NON_LOSSLESS_FEATURE]" in it }, badRes.errors.toString())
    }

    @Test
    fun `Overloaded SDK method disambiguates project subclass arguments and removes dead source-only wildcard imports`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m9-overload-wildcard")
        val javaDir = project.resolve("src/main/java/com/example/m9ov")
        Files.createDirectories(javaDir)

        Files.writeString(
            javaDir.resolve("CustomSkinTexture.java"),
            """
            package com.example.m9ov;

            import net.minecraft.client.renderer.texture.SimpleTexture;

            public class CustomSkinTexture extends SimpleTexture {
            }
            """.trimIndent(),
        )

        val proxyFile = javaDir.resolve("TextureProxy.java")
        Files.writeString(
            proxyFile,
            """
            package com.example.m9ov;

            import net.minecraft.client.renderer.texture.TextureManager;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.phys.*;

            public class TextureProxy {
                public Vec3 load(TextureManager mgr, ResourceLocation id, CustomSkinTexture tex) {
                    mgr.register(id, tex);
                    AABB box = null;
                    return Vec3.ZERO;
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")

        val out = Files.readString(proxyFile)
        assertTrue("mgr.loadTexture(id, tex);" in out, out)
        assertFalse("import net.minecraft.world.phys.*;" in out, out)
        assertTrue("import net.minecraft.util.math.vector.Vector3d;" in out, out)
        assertTrue("import net.minecraft.util.math.AxisAlignedBB;" in out, out)
        assertTrue("return Vector3d.ZERO;" in out, out)
    }

    @Test
    fun `Mixin Inject refuses void-vs-CallbackInfoReturnable return-type mismatch across 1182 to 1165`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m9-mixin-rettype")
        val javaDir = project.resolve("src/main/java/com/example/m9mix")
        Files.createDirectories(javaDir)

        Files.writeString(
            javaDir.resolve("MinecraftAttackMixin.java"),
            """
            package com.example.m9mix;

            import net.minecraft.client.Minecraft;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

            @Mixin(Minecraft.class)
            public class MinecraftAttackMixin {
                @Inject(method = "startAttack()Z", at = @At("HEAD"), cancellable = true)
                private void onStartAttack(CallbackInfoReturnable<Boolean> cir) {
                    cir.setReturnValue(false);
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.analyze(project)
        assertTrue(res.errors.any { "[MISSING_TARGET_SDK]" in it && "startAttack()Z" in it }, res.errors.toString())
    }

    @Test
    fun `DisplayTest avoids DFU Pair collision, reflection remaps Mojmap field literals, and override rename prevents super self-recursion`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m9-runtime-guards")
        val javaDir = project.resolve("src/main/java/com/example/m9rt")
        Files.createDirectories(javaDir)

        val pairFile = javaDir.resolve("DfuPairMod.java")
        Files.writeString(
            pairFile,
            """
            package com.example.m9rt;

            import com.mojang.datafixers.util.Pair;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraftforge.fml.IExtensionPoint;
            import net.minecraftforge.fml.ModLoadingContext;

            public class DfuPairMod {
                public void init() throws Exception {
                    ModLoadingContext.get().registerExtensionPoint(IExtensionPoint.DisplayTest.class,
                        () -> new IExtensionPoint.DisplayTest(() -> "ok", (a, b) -> true));
                    LivingEntity.class.getDeclaredField("f_20962_");
                    LivingEntity.class.getDeclaredField("DATA_EFFECT_COLOR_ID");
                }
            }
            """.trimIndent(),
        )

        val invFile = javaDir.resolve("DualAdapterInventory.java")
        Files.writeString(
            invFile,
            """
            package com.example.m9rt;

            import net.minecraft.world.Container;
            import net.minecraft.world.item.ItemStack;
            import net.minecraftforge.items.ItemStackHandler;

            public class DualAdapterInventory extends ItemStackHandler implements Container {
                @Override
                public ItemStack getItem(int slot) {
                    return getStackInSlot(slot);
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")

        val pairOut = Files.readString(pairFile)
        assertTrue("org.apache.commons.lang3.tuple.Pair.of(() -> \"ok\", (a, b) -> true)" in pairOut, pairOut)
        assertFalse("import org.apache.commons.lang3.tuple.Pair;" in pairOut, pairOut)
        assertTrue("LivingEntity.class.getDeclaredField(\"field_184633_f\")" in pairOut, pairOut)
        assertTrue("LivingEntity.class.getDeclaredField(\"POTION_EFFECTS\")" in pairOut, pairOut)

        val invOut = Files.readString(invFile)
        assertTrue("public ItemStack getStackInSlot(int slot)" in invOut, invOut)
        assertTrue("return super.getStackInSlot(slot);" in invOut, invOut)
    }

    @Test
    fun `BlockEntityTicker backports losslessly to ITickableTileEntity and refuses state-dependent or conflicting tickers`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m10-ticker-ok")
        val javaDir = project.resolve("src/main/java/com/example/m10tick")
        Files.createDirectories(javaDir)

        val blockFile = javaDir.resolve("HopperBlock.java")
        Files.writeString(
            blockFile,
            """
            package com.example.m10tick;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.BaseEntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityTicker;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.level.block.state.BlockState;

            public class HopperBlock extends BaseEntityBlock {
                public static BlockEntityType<HopperBE> TYPE;

                @Override
                public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
                    return new HopperBE(pos, state);
                }

                @Override
                public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
                    return level.isClientSide ? null : createTickerHelper(type, TYPE, HopperBE::serverTick);
                }
            }
            """.trimIndent(),
        )

        val beFile = javaDir.resolve("HopperBE.java")
        Files.writeString(
            beFile,
            """
            package com.example.m10tick;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public class HopperBE extends BlockEntity {
                public HopperBE(BlockPos pos, BlockState state) {
                    super(HopperBlock.TYPE, pos, state);
                }

                public static void serverTick(Level level, BlockPos pos, BlockState state, HopperBE be) {
                    be.setChanged();
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        assertTrue(res.changes.any { it.ruleId == Forge1182BlockEntityTickerBackport.RULE_BLOCK_ENTITY_TICKER }, res.changes.toString())

        val blockOut = Files.readString(blockFile)
        assertFalse("BlockEntityTicker" in blockOut, blockOut)
        assertFalse("getTicker" in blockOut, blockOut)
        assertTrue("createNewTileEntity" in blockOut, blockOut)

        val beOut = Files.readString(beFile)
        assertTrue("import net.minecraft.tileentity.ITickableTileEntity;" in beOut, beOut)
        assertTrue("implements ITickableTileEntity" in beOut, beOut)
        assertTrue("public void tick()" in beOut, beOut)
        assertTrue("if (this.world.isRemote)" in beOut, beOut)
        assertTrue("HopperBE.serverTick(this.world, this.pos, this.getBlockState(), this);" in beOut, beOut)

        // Negative 1: state-dependent getTicker must fail closed with [NON_LOSSLESS_FEATURE]
        val badStateProj = tempDir.resolve("mod-m10-ticker-state")
        val badStateDir = badStateProj.resolve("src/main/java/com/example/m10bad")
        Files.createDirectories(badStateDir)
        Files.writeString(
            badStateDir.resolve("StateBlock.java"),
            """
            package com.example.m10bad;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.BaseEntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityTicker;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.level.block.state.BlockState;

            public class StateBlock extends BaseEntityBlock {
                @Override
                public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
                    return state == null ? null : createTickerHelper(type, null, StateBE::tick);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            badStateDir.resolve("StateBE.java"),
            """
            package com.example.m10bad;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            public class StateBE extends BlockEntity {
                public StateBE(BlockPos p, BlockState s) { super(null, p, s); }
                public static void tick(Level l, BlockPos p, BlockState s, StateBE be) {}
            }
            """.trimIndent(),
        )
        val badStateRes = pass.analyze(badStateProj)
        assertTrue(badStateRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "state-dependent" in it }, badStateRes.errors.toString())

        // Negative 2: conflicting tickers for the same BlockEntity across two blocks must fail closed
        val badConflictProj = tempDir.resolve("mod-m10-ticker-conflict")
        val badConfDir = badConflictProj.resolve("src/main/java/com/example/m10conf")
        Files.createDirectories(badConfDir)
        Files.writeString(
            badConfDir.resolve("SharedBE.java"),
            """
            package com.example.m10conf;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            public class SharedBE extends BlockEntity {
                public SharedBE(BlockPos p, BlockState s) { super(null, p, s); }
                public static void tickA(Level l, BlockPos p, BlockState s, SharedBE be) {}
                public static void tickB(Level l, BlockPos p, BlockState s, SharedBE be) {}
            }
            """.trimIndent(),
        )
        Files.writeString(
            badConfDir.resolve("BlockA.java"),
            """
            package com.example.m10conf;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.BaseEntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityTicker;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.level.block.state.BlockState;
            public class BlockA extends BaseEntityBlock {
                @Override
                public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level l, BlockState s, BlockEntityType<T> t) {
                    return createTickerHelper(t, null, SharedBE::tickA);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            badConfDir.resolve("BlockB.java"),
            """
            package com.example.m10conf;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.BaseEntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityTicker;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.level.block.state.BlockState;
            public class BlockB extends BaseEntityBlock {
                @Override
                public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level l, BlockState s, BlockEntityType<T> t) {
                    return createTickerHelper(t, null, SharedBE::tickB);
                }
            }
            """.trimIndent(),
        )
        val badConfRes = pass.analyze(badConflictProj)
        assertTrue(badConfRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "conflicting" in it }, badConfRes.errors.toString())
    }

    @Test
    fun `Java 16 pattern instanceof handles if-else with &&, negated compound guard, final modifier, and ternary return`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m10-pat-ok")
        val javaDir = project.resolve("src/main/java/com/example/m10pat")
        Files.createDirectories(javaDir)

        val patFile = javaDir.resolve("PatternDemo.java")
        Files.writeString(
            patFile,
            """
            package com.example.m10pat;

            import java.util.Set;

            public class PatternDemo {
                public String handle(Object msg, Set<String> seen) {
                    if (msg instanceof final String target && seen.add(target)) {
                        return target;
                    } else {
                        return "miss";
                    }
                }

                public int guard(Object gui) {
                    if (!(gui instanceof final String text && !text.isEmpty())) {
                        return -1;
                    }
                    return text.length();
                }

                public String ternary(Object supplier) {
                    return fetch(supplier) instanceof String s ? s : null;
                }

                private Object fetch(Object o) { return o; }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(project)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")

        val out = Files.readString(patFile)
        assertTrue("boolean __mpMatched" in out, out)
        assertTrue("final String target = (String) msg;" in out, out)
        assertTrue("if (!(gui instanceof String))" in out, out)
        assertTrue("final String text = (String) gui;" in out, out)
        assertTrue("final Object __mpInst" in out, out)
        assertTrue("String s = (String) __mpInst" in out, out)
    }

    @Test
    fun `full 4-pass pipeline stages writes atomically with zero disk diff on Pass 2, Pass 3 intra-pass, Pass 4 refusal, and analyze dry-run`() {
        val pair = makeSdkPair()
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.16.5"))
        val migrationCtx = MigrationEngine.context(plan, allowExperimental = true)

        fun snapshotFiles(root: Path): Map<String, ByteArray> {
            val out = LinkedHashMap<String, ByteArray>()
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) }.sorted().forEach { f ->
                    out[root.relativize(f).toString().replace('\\', '/')] = Files.readAllBytes(f)
                }
            }
            return out
        }

        fun assertZeroDiskDiff(root: Path, before: Map<String, ByteArray>) {
            val after = snapshotFiles(root)
            assertEquals(before.keys, after.keys, "File set changed on disk despite refusal/analyze")
            for ((rel, bytes) in before) {
                assertTrue(bytes.contentEquals(after[rel]), "File '$rel' was mutated on disk despite refusal/analyze")
            }
        }

        fun seedBaseProject(root: Path) {
            val javaDir = root.resolve("src/main/java/com/example/atomic")
            val resDir = root.resolve("src/main/resources")
            val metaInf = resDir.resolve("META-INF")
            Files.createDirectories(javaDir)
            Files.createDirectories(metaInf)
            Files.writeString(
                root.resolve("build.gradle"),
                """
                plugins { id 'net.minecraftforge.gradle' version '5.1.+' }
                java.toolchain.languageVersion = JavaLanguageVersion.of(17)
                minecraft { mappings channel: 'official', version: '1.18.2' }
                dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.3.0' }
                """.trimIndent(),
            )
            Files.writeString(
                metaInf.resolve("mods.toml"),
                """
                modLoader="javafml"
                loaderVersion="[40,)"
                [[mods]]
                modId="atomicmod"
                version="1.0.0"
                [[dependencies.atomicmod]]
                modId="minecraft"
                versionRange="[1.18.2,1.19)"
                """.trimIndent(),
            )
            Files.writeString(resDir.resolve("pack.mcmeta"), """{"pack":{"description":"test","pack_format":8}}""")
            Files.writeString(
                javaDir.resolve("Clean.java"),
                """
                package com.example.atomic;
                import net.minecraft.core.BlockPos;
                public class Clean {
                    public BlockPos pos() { return BlockPos.ZERO; }
                }
                """.trimIndent(),
            )
        }

        // Case 1: Pass 2 refusal (amethyst recipe) must leave Pass 1 (build.gradle, mods.toml) and Pass 2 (pack.mcmeta) untouched on disk
        val p2Proj = tempDir.resolve("atomic-pass2-refuse")
        seedBaseProject(p2Proj)
        val recipeDir = p2Proj.resolve("src/main/resources/data/atomicmod/recipes")
        Files.createDirectories(recipeDir)
        Files.writeString(recipeDir.resolve("bad.json"), """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:amethyst_shard"}]}""")
        val p2Before = snapshotFiles(p2Proj)
        val p2Passes = Forge1182ToForge1165RulePackProvider().create(migrationCtx, PipelineOptions(sdkPair = pair))
        val p2Results = p2Passes.map { it.apply(p2Proj) }
        assertTrue(p2Results.flatMap { it.errors }.any { "[NON_LOSSLESS_FEATURE]" in it && "amethyst_shard" in it }, p2Results.toString())
        assertEquals(0, p2Results.sumOf { it.changeCount })
        assertZeroDiskDiff(p2Proj, p2Before)

        // Case 2: Pass 3 intra-pass multi-file refusal (Clean.java + Bad.java) must leave ALL files (including build.gradle, pack.mcmeta, Clean.java) untouched
        val p3Proj = tempDir.resolve("atomic-pass3-refuse")
        seedBaseProject(p3Proj)
        Files.writeString(
            p3Proj.resolve("src/main/java/com/example/atomic/Bad.java"),
            """
            package com.example.atomic;
            import net.minecraft.client.model.geom.ModelLayerLocation;
            public class Bad { ModelLayerLocation layer; }
            """.trimIndent(),
        )
        val p3Before = snapshotFiles(p3Proj)
        val p3Passes = Forge1182ToForge1165RulePackProvider().create(migrationCtx, PipelineOptions(sdkPair = pair))
        val p3Results = p3Passes.map { it.apply(p3Proj) }
        assertTrue(p3Results.flatMap { it.errors }.any { "[NON_LOSSLESS_FEATURE]" in it && "ModelLayerLocation" in it }, p3Results.toString())
        assertEquals(0, p3Results.sumOf { it.changeCount })
        assertZeroDiskDiff(p3Proj, p3Before)

        // Case 3: Pass 4 validation refusal discards Pass 1 & Pass 2 staged writes with zero disk diff
        val p4Proj = tempDir.resolve("atomic-pass4-refuse")
        seedBaseProject(p4Proj)
        val p4Before = snapshotFiles(p4Proj)
        val p4Ctx = Forge1182BackportSdkContext(pair, deferFlush = true)
        val p4r1 = Forge1182ToForge1165GradleBuildPass(p4Ctx).apply(p4Proj)
        val p4r2 = Forge1182ToForge1165ResourcePass(p4Ctx).apply(p4Proj)
        // Deliberately skip Pass 3 so Clean.java still has stale 1.18.2 BlockPos import when Pass 4 runs
        val p4r4 = Forge1182ToForge1165ValidationPass(p4Ctx).apply(p4Proj)
        assertTrue(p4r1.errors.isEmpty() && p4r2.errors.isEmpty(), "Expected Pass 1 & 2 clean")
        assertTrue(p4r4.errors.any { "unmigrated 1.18.2 Mojang import 'net.minecraft.core.BlockPos'" in it }, p4r4.errors.toString())
        assertEquals(0, p4r1.changeCount + p4r2.changeCount + p4r4.changeCount)
        assertZeroDiskDiff(p4Proj, p4Before)

        // Case 4: Clean full 4-pass analyze() reads staged Java in Pass 4 with 0 errors & 0 disk diff; subsequent apply() flushes atomically
        val okProj = tempDir.resolve("atomic-clean")
        seedBaseProject(okProj)
        val okBefore = snapshotFiles(okProj)
        val okPasses = Forge1182ToForge1165RulePackProvider().create(migrationCtx, PipelineOptions(sdkPair = pair))
        val analyzeResults = okPasses.map { it.analyze(okProj) }
        assertTrue(analyzeResults.flatMap { it.errors }.isEmpty(), "Expected 0 analyze errors: ${analyzeResults.flatMap { it.errors }}")
        assertZeroDiskDiff(okProj, okBefore)

        val applyResults = okPasses.map { it.apply(okProj) }
        assertTrue(applyResults.last().changeCount > 0)
        assertEquals(analyzeResults.sumOf { it.changeCount }, applyResults.sumOf { it.changeCount })
        assertTrue(applyResults.flatMap { it.errors }.isEmpty(), "Expected 0 apply errors: ${applyResults.flatMap { it.errors }}")
        assertTrue("1.16.5-36.2.42" in Files.readString(okProj.resolve("build.gradle")))
        assertTrue("\"pack_format\": 6" in Files.readString(okProj.resolve("src/main/resources/pack.mcmeta")))
        assertTrue("import net.minecraft.util.math.BlockPos;" in Files.readString(okProj.resolve("src/main/java/com/example/atomic/Clean.java")))
    }

    @Test
    fun `OverlayEntry parameters and fields, import-free FQN OverlayRegistry refs, and side-effectful ContainerSetSlotPacket stateId receivers fail closed`() {
        val pair = makeSdkPair()
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))

        // Positive: OverlayEntry param/field calling allowed methods + side-effect-free field receiver in ClientboundContainerSetSlotPacket
        val okProj = tempDir.resolve("carbon-b3-ok")
        val okDir = okProj.resolve("src/main/java/com/example/b3ok")
        Files.createDirectories(okDir)
        val okOverlay = okDir.resolve("ValidOverlayEntryUsage.java")
        Files.writeString(
            okOverlay,
            """
            package com.example.b3ok;

            import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
            import net.minecraft.world.inventory.AbstractContainerMenu;
            import net.minecraft.world.item.ItemStack;
            import net.minecraftforge.client.gui.OverlayRegistry;

            public class ValidOverlayEntryUsage {
                private OverlayRegistry.OverlayEntry stored;
                private AbstractContainerMenu menu;

                public boolean checkParam(OverlayRegistry.OverlayEntry entry) {
                    return entry.isEnabled() && this.stored.getDisplayName() != null;
                }

                public ClientboundContainerSetSlotPacket pkt(ItemStack stack) {
                    return new ClientboundContainerSetSlotPacket(0, this.menu.incrementStateId(), 1, stack);
                }
            }
            """.trimIndent(),
        )
        val okRes = pass.apply(okProj)
        assertTrue(okRes.errors.isEmpty(), "Unexpected errors: ${okRes.errors}")
        val okOut = Files.readString(okOverlay)
        assertTrue("ModPorterOverlayBridge.Entry stored;" in okOut, okOut)
        assertTrue("ModPorterOverlayBridge.Entry entry" in okOut, okOut)
        assertTrue("new SSetSlotPacket(0, 1, stack)" in okOut, okOut)

        // Negative 1: OverlayEntry Parameter calling unsupported method
        val negParamProj = tempDir.resolve("carbon-b3-neg-param")
        val negParamDir = negParamProj.resolve("src/main/java/com/example/b3neg1")
        Files.createDirectories(negParamDir)
        Files.writeString(
            negParamDir.resolve("BadParamEntry.java"),
            """
            package com.example.b3neg1;
            import net.minecraftforge.client.gui.OverlayRegistry;
            public class BadParamEntry {
                public void mutate(OverlayRegistry.OverlayEntry entry) {
                    entry.setEnabled(false);
                }
            }
            """.trimIndent(),
        )
        val negParamRes = pass.analyze(negParamProj)
        assertTrue(negParamRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "setEnabled/1" in it }, negParamRes.errors.toString())

        // Negative 2: OverlayEntry FieldDeclaration calling unsupported method via this.field
        val negFieldProj = tempDir.resolve("carbon-b3-neg-field")
        val negFieldDir = negFieldProj.resolve("src/main/java/com/example/b3neg2")
        Files.createDirectories(negFieldDir)
        Files.writeString(
            negFieldDir.resolve("BadFieldEntry.java"),
            """
            package com.example.b3neg2;
            import net.minecraftforge.client.gui.OverlayRegistry;
            public class BadFieldEntry {
                private OverlayRegistry.OverlayEntry saved;
                public void mutate() {
                    this.saved.setEnabled(false);
                }
            }
            """.trimIndent(),
        )
        val negFieldRes = pass.analyze(negFieldProj)
        assertTrue(negFieldRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "setEnabled/1" in it }, negFieldRes.errors.toString())

        // Negative 3: Import-free FQN MethodReferenceExpr / ClassExpr / FieldAccessExpr for OverlayRegistry / IIngameOverlay
        val negFqnProj = tempDir.resolve("carbon-b3-neg-fqn")
        val negFqnDir = negFqnProj.resolve("src/main/java/com/example/b3neg3")
        Files.createDirectories(negFqnDir)
        Files.writeString(
            negFqnDir.resolve("FqnMethodRef.java"),
            """
            package com.example.b3neg3;
            import java.util.function.Supplier;
            public class FqnMethodRef {
                public Supplier<?> leak() {
                    return net.minecraftforge.client.gui.OverlayRegistry::orderedEntries;
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            negFqnDir.resolve("FqnFieldRef.java"),
            """
            package com.example.b3neg3;
            public class FqnFieldRef {
                public Object leak() {
                    return net.minecraftforge.client.gui.IIngameOverlay.UNKNOWN_CONST;
                }
            }
            """.trimIndent(),
        )
        val negFqnRes = pass.analyze(negFqnProj)
        assertTrue(negFqnRes.errors.any { "FqnMethodRef.java" in it && "[NON_LOSSLESS_FEATURE]" in it }, negFqnRes.errors.toString())
        assertTrue(negFqnRes.errors.any { "FqnFieldRef.java" in it && "[NON_LOSSLESS_FEATURE]" in it }, negFqnRes.errors.toString())

        // Negative 4: Side-effectful receiver in 4-arg ClientboundContainerSetSlotPacket stateId must fail closed
        val negPktProj = tempDir.resolve("carbon-b3-neg-pkt")
        val negPktDir = negPktProj.resolve("src/main/java/com/example/b3neg4")
        Files.createDirectories(negPktDir)
        Files.writeString(
            negPktDir.resolve("UnsafeStateIdPacket.java"),
            """
            package com.example.b3neg4;
            import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
            import net.minecraft.world.inventory.AbstractContainerMenu;
            import net.minecraft.world.item.ItemStack;
            public class UnsafeStateIdPacket {
                private AbstractContainerMenu getMenu() { return null; }
                public ClientboundContainerSetSlotPacket pkt(ItemStack stack) {
                    return new ClientboundContainerSetSlotPacket(0, getMenu().incrementStateId(), 1, stack);
                }
            }
            """.trimIndent(),
        )
        val negPktRes = pass.analyze(negPktProj)
        assertTrue(negPktRes.errors.any { "[EVALUATION_ORDER_UNSAFE]" in it && "ClientboundContainerSetSlotPacket" in it }, negPktRes.errors.toString())
    }

    @Test
    fun `LevelAccessor scheduleTick, RenderSystem _setShaderTexture, saveWithoutMetadata in getUpdateTag, instanceof lambda ticker, and uppercase gradle properties work cleanly`() {
        val pair = makeSdkPair()
        val gradlePass = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(pair))
        val upperProps = gradlePass.rewriteProperties("MC_VERSION=1.18.2\nFORGE_VERSION=40.1.84\n")
        assertTrue("MC_VERSION=1.16.5" in upperProps, upperProps)
        assertTrue("FORGE_VERSION=36.2.42" in upperProps, upperProps)
        val archBuild = gradlePass.rewriteGradle8ArchiveProps(
            """
            jar {
                appendix MC_VERSION
                classifier = 'dev'
            }
            publishing {
                publications {
                    mavenJava(MavenPublication) {
                        artifact(reobfArtifact) {
                            classifier = null
                        }
                        artifact sourcesJar {
                            classifier 'sources'
                        }
                    }
                }
            }
            """.trimIndent(),
        )
        assertTrue("archiveAppendix = MC_VERSION" in archBuild, archBuild)
        assertTrue("archiveClassifier = 'dev'" in archBuild, archBuild)
        assertTrue("classifier = null" in archBuild, archBuild)
        assertFalse("archiveClassifier = null" in archBuild, archBuild)
        assertTrue("archiveClassifier = 'sources'" in archBuild, archBuild)

        val okProj = tempDir.resolve("m10-plopper-ok")
        val okDir = okProj.resolve("src/main/java/com/example/m10plop")
        Files.createDirectories(okDir)
        val blkFile = okDir.resolve("WaterTickerBlock.java")
        Files.writeString(
            blkFile,
            """
            package com.example.m10plop;

            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.core.BlockPos;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.BaseEntityBlock;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityTicker;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.material.Fluids;

            public class WaterTickerBlock extends BaseEntityBlock {
                public void sched(LevelAccessor level, BlockPos pos) {
                    level.scheduleTick(pos, Fluids.WATER, 5);
                    level.scheduleTick(pos, this, 10);
                    RenderSystem._setShaderTexture(0, new ResourceLocation("mod", "tex.png"));
                }

                @Override
                public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
                    return new WaterTickerBE(pos, state);
                }

                @Override
                public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
                    return (lvl, pos, st, be) -> {
                        if (be instanceof WaterTickerBE)
                            ((WaterTickerBE) be).tick();
                    };
                }
            }
            """.trimIndent(),
        )
        val beFile = okDir.resolve("WaterTickerBE.java")
        Files.writeString(
            beFile,
            """
            package com.example.m10plop;

            import net.minecraft.core.BlockPos;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public class WaterTickerBE extends BlockEntity {
                public WaterTickerBE(BlockPos pos, BlockState state) {
                    super(null, pos, state);
                }

                public void tick() {}

                @Override
                public CompoundTag getUpdateTag() {
                    return saveWithoutMetadata();
                }

                public CompoundTag full() {
                    return saveWithFullMetadata();
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val okRes = pass.apply(okProj)
        assertTrue(okRes.errors.isEmpty(), "Unexpected errors: ${okRes.errors}")

        val blkOut = Files.readString(blkFile)
        assertTrue("level.getPendingFluidTicks().scheduleTick(pos, Fluids.WATER, 5);" in blkOut, blkOut)
        assertTrue("level.getPendingBlockTicks().scheduleTick(pos, this, 10);" in blkOut, blkOut)
        assertTrue("Minecraft.getInstance().getTextureManager().bindTexture(new ResourceLocation(\"mod\", \"tex.png\"));" in blkOut, blkOut)
        assertFalse("BlockEntityTicker" in blkOut, blkOut)
        assertFalse("getTicker" in blkOut, blkOut)

        val beOut = Files.readString(beFile)
        assertTrue("implements ITickableTileEntity" in beOut, beOut)
        assertEquals(1, Regex("""public void tick\(\)""").findAll(beOut).count(), beOut)
        assertTrue("return write(new CompoundNBT());" in beOut, beOut)

        // Negative: saveWithoutMetadata() outside getUpdateTag() must fail closed
        val negProj = tempDir.resolve("m10-plopper-neg")
        val negDir = negProj.resolve("src/main/java/com/example/m10neg")
        Files.createDirectories(negDir)
        Files.writeString(
            negDir.resolve("UnsafeSaveBE.java"),
            """
            package com.example.m10neg;

            import net.minecraft.core.BlockPos;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public class UnsafeSaveBE extends BlockEntity {
                public UnsafeSaveBE(BlockPos pos, BlockState state) { super(null, pos, state); }
                public CompoundTag exportForItem() { return saveWithoutMetadata(); }
            }
            """.trimIndent(),
        )
        val negRes = pass.analyze(negProj)
        assertTrue(negRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "saveWithoutMetadata" in it }, negRes.errors.toString())
    }

    @Test
    fun `Mixin config downgrades minVersion 0_8_5 to 0_8_4 and ItemStack hurtAndBreak infers Consumer lambda parameter type`() {
        val pair = makeSdkPair()
        val gradlePass = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(pair))
        val mixinOut = gradlePass.rewriteMixinConfig("""{"required":true,"minVersion":"0.8.5","compatibilityLevel":"JAVA_17"}""")
        assertTrue(""""minVersion":"0.8.4"""" in mixinOut, mixinOut)
        assertTrue(""""compatibilityLevel":"JAVA_8"""" in mixinOut, mixinOut)
        // Older 0.8 minVersion is preserved untouched
        val mixinOld = gradlePass.rewriteMixinConfig("""{"minVersion":"0.8","compatibilityLevel":"JAVA_8"}""")
        assertEquals("""{"minVersion":"0.8","compatibilityLevel":"JAVA_8"}""", mixinOld)

        val proj = tempDir.resolve("m11-hurt-lambda")
        val dir = proj.resolve("src/main/java/com/example/m11hurt")
        Files.createDirectories(dir)
        val file = dir.resolve("CompassItem.java")
        Files.writeString(
            file,
            """
            package com.example.m11hurt;

            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;

            public class CompassItem {
                public void use(ItemStack stack, Player player, InteractionHand hand) {
                    stack.hurtAndBreak(1, player, (p) -> p.broadcastBreakEvent(hand));
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(proj)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val out = Files.readString(file)
        assertTrue("stack.damageItem(1, player, (p) -> p.sendBreakAnimation(hand));" in out, out)
    }

    @Test
    fun `N-term short-circuit pattern instanceof downlevels cleanly and refuses unsafe else shape`() {
        val pair = makeSdkPair()
        val okProj = tempDir.resolve("m11-and-chain-ok")
        val okDir = okProj.resolve("src/main/java/com/example/m11and")
        Files.createDirectories(okDir)
        val okFile = okDir.resolve("ArrowCheck.java")
        Files.writeString(
            okFile,
            """
            package com.example.m11and;

            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.projectile.Arrow;

            public class ArrowCheck {
                private Entity getTarget() { return null; }

                public void check(boolean enabled, Object second) {
                    if (enabled && getTarget() instanceof Arrow arrow && !arrow.isRemoved()) {
                        arrow.discard();
                    }
                    if (enabled && getTarget() instanceof final Arrow a && second instanceof String s && !s.isEmpty()) {
                        a.discard();
                    }
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val okRes = pass.apply(okProj)
        assertTrue(okRes.errors.isEmpty(), "Unexpected errors: ${okRes.errors}")
        val out = Files.readString(okFile)
        assertTrue("import net.minecraft.entity.projectile.ArrowEntity;" in out, out)
        assertTrue("if (enabled)" in out, out)
        assertTrue("final Object __mpInst0 = getTarget();" in out, out)
        assertTrue("if (__mpInst0 instanceof ArrowEntity)" in out, out)
        assertTrue("ArrowEntity arrow = (ArrowEntity) __mpInst0;" in out, out)
        assertTrue("final ArrowEntity a = (ArrowEntity) __mpInst1;" in out, out)
        assertTrue("if (second instanceof String)" in out, out)
        assertTrue("String s = (String) second;" in out, out)
        assertFalse("instanceof Arrow arrow" in out, out)
        assertFalse("instanceof final Arrow a" in out, out)
        assertFalse("instanceof String s" in out, out)

        // Negative: N-term middle pattern with `else` must fail closed
        val negProj = tempDir.resolve("m11-and-chain-neg")
        val negDir = negProj.resolve("src/main/java/com/example/m11andneg")
        Files.createDirectories(negDir)
        Files.writeString(
            negDir.resolve("UnsafeElseChain.java"),
            """
            package com.example.m11andneg;

            public class UnsafeElseChain {
                public int test(boolean pre, Object obj) {
                    if (pre && obj instanceof String s && !s.isEmpty()) {
                        return s.length();
                    } else {
                        return -1;
                    }
                }
            }
            """.trimIndent(),
        )
        val negRes = pass.analyze(negProj)
        assertTrue(negRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "instanceof" in it }, negRes.errors.toString())
    }

    @Test
    fun `TagKey backports verified Block, Item, EntityType, Fluid tags across files and fails closed on unsupported registries or missing vanilla tags`() {
        val pair = makeSdkPair()
        val okProj = tempDir.resolve("m11-tagkey-ok")
        val okDir = okProj.resolve("src/main/java/com/example/m11tags")
        Files.createDirectories(okDir)
        val defFile = okDir.resolve("ModTags.java")
        val useFile = okDir.resolve("TagUser.java")
        Files.writeString(
            defFile,
            """
            package com.example.m11tags;

            import net.minecraft.core.Registry;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.EntityTypeTags;
            import net.minecraft.tags.FluidTags;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.material.Fluid;
            import net.minecraftforge.registries.ForgeRegistries;

            public class ModTags {
                public static final TagKey<Item> IGNORED = ItemTags.create(new ResourceLocation("demo", "ignored"));
                public static final TagKey<Block> MY_BLOCKS = TagKey.create(Registry.BLOCK_REGISTRY, new ResourceLocation("demo", "blocks"));
                public static final TagKey<EntityType<?>> MY_MOBS = EntityTypeTags.create(new ResourceLocation("demo", "mobs"));
                public static final TagKey<Fluid> MY_FLUIDS = ForgeRegistries.FLUIDS.tags().createTagKey(new ResourceLocation("demo", "fluids"));
                public static final TagKey<EntityType<?>> BY_ID = EntityTypeTags.getTagById("demo:by_id");
                public static final java.util.List<TagKey<Block>> WHITELIST = java.util.Collections.singletonList(MY_BLOCKS);
            }
            """.trimIndent(),
        )
        Files.writeString(
            useFile,
            """
            package com.example.m11tags;

            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.material.FluidState;
            import net.minecraftforge.registries.ForgeRegistries;

            public class TagUser {
                public boolean check(ItemStack stack, BlockState state, Block blk, EntityType<?> entityType, FluidState fluidState) {
                    if (stack.is(ModTags.IGNORED) || stack.is(ItemTags.PLANKS)) return true;
                    if (state.is(ModTags.MY_BLOCKS) || state.is(BlockTags.LOGS)) return true;
                    if (blk.builtInRegistryHolder().is(ModTags.MY_BLOCKS)) return true;
                    if (ModTags.WHITELIST.stream().noneMatch(t -> ForgeRegistries.BLOCKS.tags().getTag(t).contains(blk))) return false;
                    if (entityType.is(ModTags.MY_MOBS)) return true;
                    if (fluidState.is(ModTags.MY_FLUIDS)) return true;
                    if (ForgeRegistries.ITEMS.tags().getTag(ModTags.IGNORED).contains(stack.getItem())) return true;
                    if (ForgeRegistries.ENTITIES.tags().getTag(ModTags.BY_ID).isEmpty()) return false;
                    ResourceLocation id = ModTags.IGNORED.location();
                    return id != null;
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val okRes = pass.apply(okProj)
        assertTrue(okRes.errors.isEmpty(), "Unexpected errors: ${okRes.errors}")

        val defOut = Files.readString(defFile)
        assertFalse("TagKey" in defOut, defOut)
        assertTrue("import net.minecraft.tags.ITag;" in defOut, defOut)
        assertTrue("public static final ITag.INamedTag<Item> IGNORED = ItemTags.createOptional(new ResourceLocation(\"demo\", \"ignored\"));" in defOut, defOut)
        assertTrue("public static final ITag.INamedTag<Block> MY_BLOCKS = BlockTags.createOptional(new ResourceLocation(\"demo\", \"blocks\"));" in defOut, defOut)
        assertTrue("public static final ITag.INamedTag<EntityType<?>> MY_MOBS = EntityTypeTags.createOptional(new ResourceLocation(\"demo\", \"mobs\"));" in defOut, defOut)
        assertTrue("public static final ITag.INamedTag<Fluid> MY_FLUIDS = FluidTags.createOptional(new ResourceLocation(\"demo\", \"fluids\"));" in defOut, defOut)
        assertTrue("public static final ITag.INamedTag<EntityType<?>> BY_ID = EntityTypeTags.getTagById(\"demo:by_id\");" in defOut, defOut)

        val useOut = Files.readString(useFile)
        assertTrue("stack.getItem().isIn(ModTags.IGNORED)" in useOut, useOut)
        assertTrue("stack.getItem().isIn(ItemTags.PLANKS)" in useOut, useOut)
        assertTrue("state.isIn(ModTags.MY_BLOCKS)" in useOut, useOut)
        assertTrue("state.isIn(BlockTags.LOGS)" in useOut, useOut)
        assertTrue("blk.isIn(ModTags.MY_BLOCKS)" in useOut, useOut)
        assertTrue("ModTags.WHITELIST.stream().noneMatch(t -> t.contains(blk))" in useOut, useOut)
        assertTrue("entityType.isContained(ModTags.MY_MOBS)" in useOut, useOut)
        assertTrue("fluidState.isTagged(ModTags.MY_FLUIDS)" in useOut, useOut)
        assertTrue("ModTags.IGNORED.contains(stack.getItem())" in useOut, useOut)
        assertTrue("ModTags.BY_ID.getAllElements().isEmpty()" in useOut, useOut)
        assertTrue("ModTags.IGNORED.getName()" in useOut, useOut)
        assertFalse(".tags()" in useOut, useOut)

        // Negative 1: TagKey<Biome> + TagKey.create(BIOME_REGISTRY) + TagKey.codec + raw TagKey + ForgeRegistries.BIOMES.tags()
        val negProj = tempDir.resolve("m11-tagkey-neg")
        val negDir = negProj.resolve("src/main/java/com/example/m11tagsneg")
        Files.createDirectories(negDir)
        Files.writeString(
            negDir.resolve("BadTags.java"),
            """
            package com.example.m11tagsneg;

            import net.minecraft.core.Registry;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraftforge.registries.ForgeRegistries;

            public class BadTags {
                public static final TagKey<Biome> BIOME_TAG = TagKey.create(Registry.BIOME_REGISTRY, new ResourceLocation("demo", "b"));
                public static final Object CODEC = TagKey.codec(Registry.ITEM_REGISTRY);
                public boolean check(BlockState state, Object raw) {
                    boolean a = raw instanceof TagKey;
                    boolean b = state.is(BlockTags.CANDLES);
                    boolean c = ForgeRegistries.BIOMES.tags().getTag(BIOME_TAG).contains(null);
                    return a || b || c;
                }
            }
            """.trimIndent(),
        )
        val negRes = pass.analyze(negProj)
        assertTrue(negRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "Biome" in it }, negRes.errors.toString())
        assertTrue(negRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "BIOME_REGISTRY" in it }, negRes.errors.toString())
        assertTrue(negRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "codec" in it }, negRes.errors.toString())
        assertTrue(negRes.errors.any { "[MISSING_TARGET_SDK]" in it && "CANDLES" in it }, negRes.errors.toString())
        assertTrue(negRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "BIOMES.tags()" in it }, negRes.errors.toString())
    }

    @Test
    fun `getEntitiesOfClass Predicate lambda infers entity class from ClassExpr arg`() {
        val pair = makeSdkPair()
        val proj = tempDir.resolve("m11-ent-lambda")
        val dir = proj.resolve("src/main/java/com/example/m11ent")
        Files.createDirectories(dir)
        val file = dir.resolve("EntityScan.java")
        Files.writeString(
            file,
            """
            package com.example.m11ent;

            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.phys.AABB;

            public class EntityScan {
                public Object scan(Level level, AABB box) {
                    return level.getEntitiesOfClass(Entity.class, box, e -> !e.isRemoved());
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(proj)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val out = Files.readString(file)
        assertTrue("e -> !e.removed" in out, out)
    }

    @Test
    fun `Block fallOn 5-arg backports losslessly to Block onFallenUpon 4-arg and refuses side-effectful state arg`() {
        val pair = makeSdkPair()
        val okProj = tempDir.resolve("m11-fallon-ok")
        val okDir = okProj.resolve("src/main/java/com/example/m11fall")
        Files.createDirectories(okDir)
        val okFile = okDir.resolve("SoftBlock.java")
        Files.writeString(
            okFile,
            """
            package com.example.m11fall;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;

            public class SoftBlock extends Block {
                @Override
                public void fallOn(Level world, BlockState state, BlockPos pos, Entity entity, float fallDistance) {
                    super.fallOn(world, state, pos, entity, fallDistance * 0.5F);
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val okRes = pass.apply(okProj)
        assertTrue(okRes.errors.isEmpty(), "Unexpected errors: ${okRes.errors}")
        val out = Files.readString(okFile)
        assertTrue("public void onFallenUpon(World world, BlockPos pos, Entity entity, float fallDistance)" in out, out)
        assertTrue("super.onFallenUpon(world, pos, entity, fallDistance * 0.5F);" in out, out)
        assertFalse("fallOn(" in out, out)
        val inherited = """
            package com.example.m11fall;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.HorizontalDirectionalBlock;
            import net.minecraft.world.level.block.state.BlockState;
            class SoftBlock extends HorizontalDirectionalBlock {
                public void fallOn(Level w, BlockState state, BlockPos p, Entity e, float d) {
                    super.fallOn(w, state, p, e, d);
                }
            }
        """.trimIndent()
        Files.writeString(okFile, inherited)
        val inheritedResult = pass.apply(okProj)
        assertEquals(0, inheritedResult.errorCount, inheritedResult.toString())
        assertTrue("super.onFallenUpon(w, p, e, d);" in Files.readString(okFile))

        // Negative: side-effectful BlockState arg in 5-arg fallOn call must refuse
        val negProj = tempDir.resolve("m11-fallon-neg")
        val negDir = negProj.resolve("src/main/java/com/example/m11fallneg")
        Files.createDirectories(negDir)
        Files.writeString(
            negDir.resolve("UnsafeFall.java"),
            """
            package com.example.m11fallneg;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;

            public class UnsafeFall {
                private BlockState computeState() { return null; }
                public void call(Block b, Level w, BlockPos p, Entity e) {
                    b.fallOn(w, computeState(), p, e, 2.0F);
                }
            }
            """.trimIndent(),
        )
        val negRes = pass.analyze(negProj)
        assertTrue(negRes.errors.any { "[EVALUATION_ORDER_UNSAFE]" in it && "fallOn" in it }, negRes.errors.toString())
    }

    @Test
    fun `subclass declaring unchanged field prevents ancestor field rename hijack such as TextComponent EMPTY`() {
        val pair = makeSdkPair()
        val proj = tempDir.resolve("m11-field-shadow")
        val dir = proj.resolve("src/main/java/com/example/m11shadow")
        Files.createDirectories(dir)
        val file = dir.resolve("EmptyTextUse.java")
        Files.writeString(
            file,
            """
            package com.example.m11shadow;

            import net.minecraft.network.chat.FormattedText;
            import net.minecraft.network.chat.MutableComponent;
            import net.minecraft.network.chat.TextComponent;

            public class EmptyTextUse {
                public MutableComponent make() {
                    FormattedText ft = FormattedText.EMPTY;
                    return ft != null ? TextComponent.EMPTY.copy() : null;
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(proj)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val out = Files.readString(file)
        assertTrue("ITextProperties ft = ITextProperties.field_240651_c_;" in out, out)
        assertTrue("StringTextComponent.EMPTY.deepCopy()" in out, out)
        assertFalse("StringTextComponent.field_240651_c_" in out, out)
    }

    @Test
    fun `5-arg Screen renderComponentTooltip with default Minecraft font backports to func_243308_b and refuses custom font`() {
        val pair = makeSdkPair()
        val okProj = tempDir.resolve("m11-tooltip-ok")
        val okDir = okProj.resolve("src/main/java/com/example/m11tip")
        Files.createDirectories(okDir)
        val okFile = okDir.resolve("TipHelper.java")
        Files.writeString(
            okFile,
            """
            package com.example.m11tip;

            import com.mojang.blaze3d.vertex.PoseStack;
            import java.util.Collections;
            import net.minecraft.client.Minecraft;
            import net.minecraft.network.chat.Component;

            public class TipHelper {
                public static void draw(PoseStack poseStack, Component tip, int x, int y) {
                    Minecraft mc = Minecraft.getInstance();
                    mc.screen.renderComponentTooltip(poseStack, Collections.singletonList(tip), x, y, mc.font);
                    final Minecraft singleton = Minecraft.getInstance();
                    Minecraft.getInstance().screen.renderComponentTooltip(poseStack, Collections.singletonList(tip), x, y, singleton.font);
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val okRes = pass.apply(okProj)
        assertTrue(okRes.errors.isEmpty(), "Unexpected errors: ${okRes.errors}")
        val out = Files.readString(okFile)
        assertTrue("mc.currentScreen.func_243308_b(poseStack, Collections.singletonList(tip), x, y);" in out, out)
        assertTrue("Minecraft.getInstance().currentScreen.func_243308_b(" in out, out)

        // Negative: custom non-default Font must fail closed
        val negProj = tempDir.resolve("m11-tooltip-neg")
        val negDir = negProj.resolve("src/main/java/com/example/m11tipneg")
        Files.createDirectories(negDir)
        Files.writeString(
            negDir.resolve("CustomFontTip.java"),
            """
            package com.example.m11tipneg;

            import com.mojang.blaze3d.vertex.PoseStack;
            import java.util.Collections;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.network.chat.Component;

            public class CustomFontTip {
                public static void draw(Screen s, PoseStack poseStack, Component tip, Font customFont) {
                    s.renderComponentTooltip(poseStack, Collections.singletonList(tip), 0, 0, customFont);
                }
            }
            """.trimIndent(),
        )
        val customFile = negDir.resolve("CustomFontTip.java")
        val custom = Files.readString(customFile)
        for (spelling in listOf("customFont", "font")) {
            val input = custom.replace("customFont", spelling)
            Files.writeString(customFile, input)
            val negRes = pass.apply(negProj)
            assertTrue(negRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "renderComponentTooltip" in it }, negRes.errors.toString())
            assertEquals(input, Files.readString(customFile))
        }
    }

    @Test
    fun `BlockEntityRenderer BlockEntityRenderers register and lossless BlockEntityRendererProvider Context backport cleanly and refuse bakeLayer or multi-inheritance`() {
        val pair = makeSdkPair()
        val okProj = tempDir.resolve("m12-ber-ok")
        val okDir = okProj.resolve("src/main/java/com/example/m12ber")
        Files.createDirectories(okDir)
        val renFile = okDir.resolve("DemoBER.java")
        Files.writeString(
            renFile,
            """
            package com.example.m12ber;

            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
            import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
            import net.minecraft.client.resources.model.BakedModel;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityType;

            public class DemoBER implements BlockEntityRenderer<BlockEntity> {
                private final BlockEntityRenderDispatcher dispatcher;
                private final Font font;

                public DemoBER(BlockEntityRendererProvider.Context ctx) {
                    this.dispatcher = ctx.getBlockEntityRenderDispatcher();
                    this.font = ctx.getFont();
                }

                public BakedModel getItemModel(ItemStack stack, Level level) {
                    Font f = dispatcher.font;
                    return Minecraft.getInstance().getItemRenderer().getModel(stack, level, null, 0);
                }

                @Override
                public boolean shouldRenderOffScreen(BlockEntity be) {
                    return true;
                }

                public static void register(BlockEntityType<BlockEntity> type) {
                    BlockEntityRenderers.register(type, DemoBER::new);
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val okRes = pass.apply(okProj)
        assertTrue(okRes.errors.isEmpty(), "Unexpected errors: ${okRes.errors}")
        val out = Files.readString(renFile)
        assertTrue("public class DemoBER extends TileEntityRenderer<TileEntity>" in out, out)
        assertTrue("public DemoBER(TileEntityRendererDispatcher ctx)" in out, out)
        assertTrue("super(ctx);" in out, out)
        assertTrue("this.dispatcher = ctx;" in out, out)
        assertTrue("this.font = ctx.fontRenderer;" in out, out)
        assertTrue("FontRenderer f = dispatcher.fontRenderer;" in out, out)
        assertTrue("getItemModelWithOverrides(stack, level, null)" in out, out)
        assertTrue("public boolean isGlobalRenderer(TileEntity be)" in out, out)
        assertTrue("ClientRegistry.bindTileEntityRenderer(type, DemoBER::new);" in out, out)
        assertFalse("BlockEntityRendererProvider" in out, out)
        assertFalse("BlockEntityRenderers" in out, out)

        // Negative: bakeLayer, non-zero ItemRenderer seed, and 1.17+ getViewDistance must fail closed
        val negProj = tempDir.resolve("m12-ber-neg")
        val negDir = negProj.resolve("src/main/java/com/example/m12berneg")
        Files.createDirectories(negDir)
        Files.writeString(
            negDir.resolve("BadBER.java"),
            """
            package com.example.m12berneg;

            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
            import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;

            public class BadBER implements BlockEntityRenderer<BlockEntity> {
                private final Object baked;

                public BadBER(BlockEntityRendererProvider.Context ctx) {
                    this.baked = ctx.bakeLayer(null);
                }

                @Override
                public int getViewDistance() {
                    return 64;
                }

                public Object nonZeroSeed(ItemStack stack, Level level) {
                    return Minecraft.getInstance().getItemRenderer().getModel(stack, level, null, 42);
                }
            }
            """.trimIndent(),
        )
        val negRes = pass.analyze(negProj)
        assertTrue(negRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "bakeLayer" in it }, negRes.errors.toString())
        assertTrue(negRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "getViewDistance" in it }, negRes.errors.toString())
        assertTrue(negRes.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "non-zero/dynamic seed" in it }, negRes.errors.toString())
    }

    @Test
    fun `Tags bind and Access Transformer TagKey wrapper methods backport losslessly to 1_16_5 makeWrapperTag and getTagById`() {
        val pair = makeSdkPair()
        val proj = tempDir.resolve("m12-tags-bind")
        val dir = proj.resolve("src/main/java/com/example/m12tagbind")
        val metaInf = proj.resolve("src/main/resources/META-INF")
        Files.createDirectories(dir)
        Files.createDirectories(metaInf)
        val file = dir.resolve("TagBindDemo.java")
        Files.writeString(
            file,
            """
            package com.example.m12tagbind;

            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.EntityTypeTags;
            import net.minecraft.tags.FluidTags;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.material.Fluid;

            public class TagBindDemo {
                public static final TagKey<Block> B = BlockTags.bind("demo:b");
                public static final TagKey<Item> I = ItemTags.bind("demo:i");
                public static final TagKey<EntityType<?>> E = EntityTypeTags.bind("demo:e");
                public static final TagKey<Fluid> F = FluidTags.bind("demo:f");
            }
            """.trimIndent(),
        )
        val atFile = metaInf.resolve("accesstransformer.cfg")
        Files.writeString(
            atFile,
            "public net.minecraft.tags.ItemTags m_203854_(Ljava/lang/String;)Lnet/minecraft/tags/TagKey; # bind\n",
        )
        val ctx = Forge1182BackportSdkContext(pair)
        val resPass = Forge1182ToForge1165ResourcePass(ctx)
        val resRes = resPass.apply(proj)
        assertTrue(resRes.errors.isEmpty(), "Unexpected AT errors: ${resRes.errors}")
        val atOut = Files.readString(atFile)
        assertTrue("public net.minecraft.tags.ItemTags func_199901_a(Ljava/lang/String;)Lnet/minecraft/tags/ITag\$INamedTag;" in atOut, atOut)

        val apiPass = Forge1182ToForge1165TypedApiPass(ctx)
        val apiRes = apiPass.apply(proj)
        assertTrue(apiRes.errors.isEmpty(), "Unexpected API errors: ${apiRes.errors}")
        val out = Files.readString(file)
        assertTrue("BlockTags.makeWrapperTag(\"demo:b\")" in out, out)
        assertTrue("ItemTags.makeWrapperTag(\"demo:i\")" in out, out)
        assertTrue("EntityTypeTags.getTagById(\"demo:e\")" in out, out)
        assertTrue("FluidTags.makeWrapperTag(\"demo:f\")" in out, out)
    }

    @Test
    fun `multi-level BlockEntity hierarchy trailing BlockPos BlockState constructors backport cleanly and refuse side-effectful args`() {
        val pair = makeSdkPair()
        val okProj = tempDir.resolve("m12-be-hier-ok")
        val okDir = okProj.resolve("src/main/java/com/example/m12be")
        Files.createDirectories(okDir)
        val baseFile = okDir.resolve("BaseInvBE.java")
        val childFile = okDir.resolve("HeaterBE.java")
        val blkFile = okDir.resolve("HeaterBlock.java")
        Files.writeString(
            baseFile,
            """
            package com.example.m12be;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.level.block.state.BlockState;

            public abstract class BaseInvBE extends BlockEntity {
                protected final int slots;
                public BaseInvBE(BlockEntityType<?> type, int slots, BlockPos pos, BlockState state) {
                    super(type, pos, state);
                    this.slots = slots;
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            childFile,
            """
            package com.example.m12be;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.state.BlockState;

            public class HeaterBE extends BaseInvBE {
                public HeaterBE(BlockPos pos, BlockState state) {
                    super(null, 1, pos, state);
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            blkFile,
            """
            package com.example.m12be;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.EntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public class HeaterBlock extends Block implements EntityBlock {
                @Override
                public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
                    return new HeaterBE(pos, state);
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val okRes = pass.apply(okProj)
        assertTrue(okRes.errors.isEmpty(), "Unexpected errors: ${okRes.errors}")
        val baseOut = Files.readString(baseFile)
        val childOut = Files.readString(childFile)
        val blkOut = Files.readString(blkFile)
        assertTrue("public BaseInvBE(TileEntityType<?> type, int slots)" in baseOut, baseOut)
        assertTrue("super(type);" in baseOut, baseOut)
        assertTrue("public HeaterBE()" in childOut, childOut)
        assertTrue("super(null, 1);" in childOut, childOut)
        assertTrue("public TileEntity createNewTileEntity(IBlockReader worldIn)" in blkOut, blkOut)
        assertTrue("return new HeaterBE();" in blkOut, blkOut)

        // Negative: side-effectful trailing pos/state args in `new HeaterBE(computePos(), state)` must refuse
        val negProj = tempDir.resolve("m12-be-hier-neg")
        val negDir = negProj.resolve("src/main/java/com/example/m12beneg")
        Files.createDirectories(negDir)
        Files.writeString(
            negDir.resolve("SimpleBE.java"),
            """
            package com.example.m12beneg;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            public class SimpleBE extends BlockEntity {
                public SimpleBE(BlockPos pos, BlockState state) { super(null, pos, state); }
                private static BlockPos computePos() { return null; }
                public static SimpleBE make(BlockState s) { return new SimpleBE(computePos(), s); }
            }
            """.trimIndent(),
        )
        val original = Files.readString(negDir.resolve("SimpleBE.java"))
        val negRes = pass.apply(negProj)
        assertEquals(original, Files.readString(negDir.resolve("SimpleBE.java")))
        assertTrue(negRes.errors.any { "[EVALUATION_ORDER_UNSAFE]" in it && "SimpleBE" in it }, negRes.errors.toString())
    }

    @Test
    fun ambiguousBlockEntityConstructorsRefuseAtomically() {
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(makeSdkPair()))
        val file = Files.createDirectories(tempDir.resolve("src/main/java/demo")).resolve("Demo.java")
        for (ctor in listOf("Demo(int x, int y) { this(null, null); }", "Demo() { this(null, null); }")) {
            val before = """
                package demo;
                import net.minecraft.core.BlockPos;
                import net.minecraft.world.level.block.entity.BlockEntity;
                import net.minecraft.world.level.block.state.BlockState;
                class Demo extends BlockEntity {
                    Demo(BlockPos pos, BlockState state) { super(null, pos, state); }
                    $ctor
                }
            """.trimIndent()
            Files.writeString(file, before)
            val result = pass.apply(tempDir)
            assertTrue(result.errors.any { "[AMBIGUOUS_TARGET]" in it && "Demo" in it }, result.errors.toString())
            assertEquals(before, Files.readString(file))
        }
    }

    @Test
    fun `hybrid ScreenEvent InitGuiEvent Post getScreen, Camera getPosition, LookControl hasWanted, MinecraftServer playerDataStorage, and DisplayEffectsScreen doRenderEffects backport cleanly`() {
        val pair = makeSdkPair()
        val proj = tempDir.resolve("m12-misc-renames")
        val dir = proj.resolve("src/main/java/com/example/m12misc")
        Files.createDirectories(dir)
        val file = dir.resolve("MiscRenames.java")
        Files.writeString(
            file,
            """
            package com.example.m12misc;

            import net.minecraft.client.Camera;
            import net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.world.entity.ai.control.LookControl;
            import net.minecraft.world.phys.Vec3;
            import net.minecraftforge.client.event.ScreenEvent;

            public class MiscRenames {
                public static Object screenOf(ScreenEvent.InitGuiEvent.Post event) {
                    return event.getScreen();
                }

                public static Vec3 camPos(Camera cam) {
                    return cam.getPosition();
                }

                public static Object dataOf(MinecraftServer server) {
                    return server.playerDataStorage;
                }

                public static class MyLook extends LookControl {
                    public void copy(LookControl other) {
                        hasWanted = other.isHasWanted();
                    }
                }

                public abstract static class MyInv extends EffectRenderingInventoryScreen {
                    public void toggle(boolean v) {
                        doRenderEffects = v;
                    }
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(proj)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val out = Files.readString(file)
        assertTrue("event.getGui()" in out, out)
        assertTrue("cam.getProjectedView()" in out, out)
        assertTrue("server.playerDataManager" in out, out)
        assertTrue("isLooking = other.getIsLooking();" in out, out)
        assertTrue("hasActivePotionEffects = v;" in out, out)
    }

    @Test
    fun `GradleBuildPass injects Mixin annotationProcessor when refmap configured and preserves deferred curseforge task hooks`() {
        val pair = makeSdkPair()
        val gradlePass = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(pair))
        val input = """
            apply plugin: 'net.minecraftforge.gradle'
            apply plugin: 'org.spongepowered.mixin'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.3.0'
            }
            mixin {
                add sourceSets.main, "demo.refmap.json"
            }
            tasks.getByName("curseforge").doLast {
                println 'done'
            }
        """.trimIndent()
        val out = gradlePass.rewriteBuildGradle(input)
        assertTrue("annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'" in out, out)
        assertTrue("modporterCurseforgeDoLast {" in out && "task.doLast(action)" in out, out)
        assertTrue("CurseForge upload unavailable" in out && "println 'done'" in out, out)
        assertFalse("findByName" in out, out)
        assertEquals(out, gradlePass.rewriteBuildGradle(out))
        val required = input.replace(
            """
            tasks.getByName("curseforge").doLast {
                println 'done'
            }
            """.trimIndent(),
            """tasks.getByName("curseforge").dependsOn otherTask""",
        )
        assertTrue("""tasks.getByName("curseforge").dependsOn otherTask""" in gradlePass.rewriteBuildGradle(required))

        // Negative: do NOT duplicate existing annotationProcessor and do NOT rewrite when cursegradle plugin is present
        val withPlugins = """
            apply plugin: 'net.minecraftforge.gradle'
            apply plugin: 'org.spongepowered.mixin'
            apply plugin: 'com.matthewprenger.cursegradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.3.0'
                annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'
            }
            mixin {
                add sourceSets.main, "demo.refmap.json"
            }
            tasks.getByName("curseforge").doLast {
                println 'done'
            }
        """.trimIndent()
        val out2 = gradlePass.rewriteBuildGradle(withPlugins)
        assertEquals(1, Regex("org\\.spongepowered:mixin:0\\.8\\.5:processor").findAll(out2).count(), out2)
        assertTrue("""tasks.getByName("curseforge").doLast""" in out2, out2)
    }

    @Test
    fun `1_17 ParticleTypes constants refuse fail-closed with MISSING_TARGET_SDK while 1_16_5 constants pass`() {
        val pair = makeSdkPair()
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))

        val okProj = tempDir.resolve("m12-pt-ok")
        val okDir = okProj.resolve("src/main/java/com/example/m12ptok")
        Files.createDirectories(okDir)
        Files.writeString(
            okDir.resolve("OkParticles.java"),
            """
            package com.example.m12ptok;
            import net.minecraft.core.particles.ParticleTypes;
            public class OkParticles {
                public static Object ok() { return ParticleTypes.FLAME; }
            }
            """.trimIndent(),
        )
        val okRes = pass.analyze(okProj)
        assertTrue(okRes.errors.isEmpty(), "Unexpected errors: ${okRes.errors}")

        val negProj = tempDir.resolve("m12-pt-neg")
        val negDir = negProj.resolve("src/main/java/com/example/m12ptneg")
        Files.createDirectories(negDir)
        Files.writeString(
            negDir.resolve("BadParticles.java"),
            """
            package com.example.m12ptneg;
            import net.minecraft.core.particles.ParticleTypes;
            import static net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK;
            public class BadParticles {
                public static Object bad() { return ParticleTypes.GLOW_SQUID_INK != null ? ELECTRIC_SPARK : null; }
            }
            """.trimIndent(),
        )
        val negRes = pass.analyze(negProj)
        assertTrue(negRes.errors.any { "[MISSING_TARGET_SDK]" in it && "GLOW_SQUID_INK" in it }, negRes.errors.toString())
        assertTrue(negRes.errors.any { "[MISSING_TARGET_SDK]" in it && "ELECTRIC_SPARK" in it }, negRes.errors.toString())
    }

    @Test
    fun `explicit generic type witness, chained reverse method return type, RecipeBook initVisuals, and ext refMap Mixin AP backport cleanly`() {
        val pair = makeSdkPair()
        val gradlePass = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(pair))
        val legacyRefmapBg = """
            apply plugin: "net.minecraftforge.gradle"
            apply plugin: "org.spongepowered.mixin"
            sourceSets { main { ext.refMap = "refmap.demo.json" } }
            dependencies {
                minecraft([group: "net.minecraftforge", name: "forge", version: "1.18.2-40.3.0"])
            }
        """.trimIndent()
        val bgOut = gradlePass.rewriteBuildGradle(legacyRefmapBg)
        assertTrue("annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'" in bgOut, bgOut)

        val proj = tempDir.resolve("m12-witness-chain")
        val dir = proj.resolve("src/main/java/com/example/m12wc")
        Files.createDirectories(dir)
        val file = dir.resolve("WitnessAndChain.java")
        Files.writeString(
            file,
            """
            package com.example.m12wc;

            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.world.phys.Vec3;
            import net.minecraftforge.client.event.DrawSelectionEvent;
            import net.minecraftforge.common.util.LogicalSidedProvider;

            public class WitnessAndChain {
                public static Object check(DrawSelectionEvent.HighlightBlock ev, RecipeBookComponent rb) {
                    rb.initVisuals(true);
                    Vec3 pos = ev.getInfo().getPosition();
                    boolean active = LogicalSidedProvider.INSTANCE.<Minecraft>get(null).isWindowActive();
                    Object scr = LogicalSidedProvider.INSTANCE.<Minecraft>get(null).screen;
                    Object pds = LogicalSidedProvider.INSTANCE.<MinecraftServer>get(null).playerDataStorage;
                    return active && pos != null && scr != null ? pds : null;
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val res = pass.apply(proj)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val out = Files.readString(file)
        assertTrue("rb.initSearchBar(true);" in out, out)
        assertTrue("ev.getInfo().getProjectedView();" in out, out)
        assertTrue("LogicalSidedProvider.INSTANCE.<Minecraft>get(null).isGameFocused()" in out, out)
        assertTrue("LogicalSidedProvider.INSTANCE.<Minecraft>get(null).currentScreen" in out, out)
        assertTrue("LogicalSidedProvider.INSTANCE.<MinecraftServer>get(null).playerDataManager" in out, out)
    }

    @Test
    fun declaredMixinConfigsUseLockedRuntimeAndPreserveExplicitMinimum() {
        val root = Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(tempDir.resolve("build.gradle"), """
            mixin {
                add sourceSets.main, 'sample.refmap.json'
                config 'mixins.client.json'
                config "sample_mixins.json"
                // config "unused_mixins.json"
            }
        """.trimIndent())
        val client = root.resolve("mixins.client.json")
        val custom = root.resolve("sample_mixins.json")
        val unrelated = root.resolve("unused_mixins.json")
        Files.writeString(client, """{"package":"demo.mixins","client":["Hooks"],"refmap":"sample.refmap.json"}""")
        val declared = """{"package":"demo.mixins","mixins":["Hooks"],"minVersion":"0.8","compatibilityLevel":"JAVA_17","required":true}"""
        Files.writeString(custom, declared)
        Files.writeString(unrelated, declared)
        val sdk = makeSdkPair(mixinVersions = "0.8.5" to "0.8.4")
        val pass = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(sdk))
        val result = pass.apply(tempDir)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertTrue(""""minVersion": "0.8.4"""" in Files.readString(client))
        assertFalse("compatibilityLevel" in Files.readString(client))
        assertTrue("sample.refmap.json" in Files.readString(client))
        assertEquals(declared.replace("JAVA_17", "JAVA_8"), Files.readString(custom))
        assertEquals(declared, Files.readString(unrelated))
        assertTrue(pass.apply(tempDir).changes.none { it.ruleId == Forge1182ToForge1165GradleBuildPass.RULE_MIXIN_CONFIG })
    }

    @Test
    fun declaredMixinRefusesMissingOrUnexpectedRuntimeWithoutWriting() {
        val root = Files.createDirectories(tempDir.resolve("src/main/resources"))
        val config = root.resolve("sample_mixins.json")
        val source = """{"package":"demo","client":["Hook"],"compatibilityLevel":"JAVA_17"}"""
        Files.writeString(config, source)
        val build = tempDir.resolve("build.gradle")
        val original = "mixin {\n config 'sample_mixins.json'\n}\nminecraft 'net.minecraftforge:forge:1.18.2-40.3.0'"
        Files.writeString(build, original)
        for (versions in listOf(null, "0.8.5" to "0.8.3", "0.8.6" to "0.8.4")) {
            val sdk = makeSdkPair(mixinVersions = versions)
            val result = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(sdk)).apply(tempDir)
            assertTrue(result.errors.any { "paired Mixin" in it }, result.errors.toString())
            assertEquals(source, Files.readString(config))
            assertEquals(original, Files.readString(build))
        }
    }

    @Test
    fun declaredMixinRefusesConflictsAndRuntimeExtensionsAtomically() {
        val root = Files.createDirectories(tempDir.resolve("src/main/resources"))
        Files.writeString(tempDir.resolve("build.gradle"), "mixin {\n config 'a_mixins.json'\n config 'b_mixins.json'\n}")
        val good = root.resolve("a_mixins.json")
        val bad = root.resolve("b_mixins.json")
        val original = """{"package":"demo","client":["Hook"]}"""
        Files.writeString(good, original)
        val sdk = makeSdkPair(mixinVersions = "0.8.5" to "0.8.4")
        for (prop in listOf(
            """"minVersion":"0.8","minVersion":"0.8.5"""", """"minVersion":"0.9"""",
            """"compatibilityLevel":"JAVA_21"""", """"plugin":"demo.Plugin"""", """"client":42""",
        )) {
            val invalid = original.dropLast(1) + ",$prop}"
            Files.writeString(bad, invalid)
            val result = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(sdk)).apply(tempDir)
            assertTrue(result.errors.any { "NON_LOSSLESS_FEATURE" in it }, result.errors.toString())
            assertEquals(original, Files.readString(good))
            assertEquals(invalid, Files.readString(bad))
        }
    }

    @Test
    fun imcStreamProvesLambdaOwnerWithoutChangingUnrelatedStreams() {
        val file = Files.createDirectories(tempDir.resolve("src/main/java/demo")).resolve("Messages.java")
        Files.writeString(file, """
            package demo;
            import net.minecraftforge.fml.event.lifecycle.InterModProcessEvent;
            import java.util.stream.Stream;
            class Messages {
                Stream<Messages> getIMCStream() { return null; }
                java.util.function.Supplier<?> messageSupplier() { return null; }
                void read(InterModProcessEvent event, Messages other) {
                    event.getIMCStream().map(msg -> msg.messageSupplier().get()).count();
                    other.getIMCStream().map(msg -> msg.messageSupplier().get()).count();
                    event.getIMCStream().map(msg -> other.messageSupplier().get()).count();
                }
            }
        """.trimIndent())
        val result = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(makeSdkPair())).apply(tempDir)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val output = Files.readString(file)
        assertTrue("event.getIMCStream().map(msg -> msg.getMessageSupplier().get()).count()" in output, output)
        assertTrue("other.getIMCStream().map(msg -> msg.messageSupplier().get()).count()" in output, output)
        assertTrue("msg -> other.messageSupplier().get()" in output, output)
    }

    @Test
    fun imcStreamRefusesDifferentTargetGenericElementBeforeWriting() {
        val file = Files.createDirectories(tempDir.resolve("src/main/java/demo")).resolve("Messages.java")
        val input = """
            package demo;
            import net.minecraftforge.fml.event.lifecycle.InterModProcessEvent;
            class Messages {
                void read(InterModProcessEvent event) {
                    event.getIMCStream().map(m -> m.messageSupplier().get()).count();
                }
            }
        """.trimIndent()
        Files.writeString(file, input)
        val sdk = makeSdkPair(imcTargetElement = "java/lang/Object")
        val result = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(sdk)).apply(tempDir)
        assertTrue(result.errors.any { "MISSING_TARGET_SDK" in it && "getIMCStream" in it }, result.errors.toString())
        assertEquals(input, Files.readString(file))
    }

    @Test
    fun forgeCheckResultReadsPreserveReceiverEvaluationAndUnrelatedMethods() {
        val file = Files.createDirectories(tempDir.resolve("src/main/java/demo")).resolve("Checks.java")
        Files.writeString(file, """
            package demo;
            import net.minecraftforge.fml.VersionChecker.CheckResult;
            class Checks {
                CheckResult next() { return null; }
                Object read(CheckResult result, Other other) {
                    Object version = result.target();
                    Object changes = result.changes();
                    String url = result.url();
                    other.status();
                    return next().status() == result.status();
                }
            }
            class Other { int status() { return 0; } }
        """.trimIndent())
        val result = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(makeSdkPair())).apply(tempDir)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val out = Files.readString(file)
        assertTrue("return next().status == result.status;" in out, out)
        assertTrue("other.status();" in out, out)
        for (name in listOf("target", "changes", "url")) assertTrue("result.$name;" in out, out)
    }

    @Test
    fun forgeCheckResultRefusesMismatchedFieldAndDiscardedReadAtomically() {
        val file = Files.createDirectories(tempDir.resolve("src/main/java/demo")).resolve("Checks.java")
        val original = """
            package demo;
            import net.minecraftforge.fml.VersionChecker.CheckResult;
            class Checks {
                void inspect(CheckResult value) {
                    Object status = value.status();
                    value.url();
                    java.util.function.Function<CheckResult, String> url = CheckResult::url;
                }
            }
        """.trimIndent()
        Files.writeString(file, original)
        val sdk = makeSdkPair(statusDescriptor = "Ljava/lang/String;")
        val context = Forge1182BackportSdkContext(sdk, deferFlush = true)
        val clean = file.resolveSibling("Clean.java")
        val unchanged = "package demo; import net.minecraft.core.BlockPos; class Clean { BlockPos pos; }"
        Files.writeString(clean, unchanged)
        val result = Forge1182ToForge1165TypedApiPass(context).apply(tempDir)
        val reasons = result.refusals.map { it.reason }
        assertTrue(reasons.any { "MISSING_TARGET_SDK" in it && "status" in it }, reasons.toString())
        assertTrue(reasons.any { "NON_LOSSLESS_FEATURE" in it && "url()" in it }, reasons.toString())
        assertTrue(reasons.any { "NON_LOSSLESS_FEATURE" in it && "CheckResult::url" in it }, reasons.toString())
        assertTrue(result.refusals.all { it.file == tempDir.relativize(file) && it.line > 0 })
        val outcome = result.ruleOutcomes().single { it.ruleId == Forge1182SemanticRewriters.RULE_CHECK_RESULT }
        assertTrue(outcome.registered)
        assertEquals(3, outcome.refused)
        assertEquals(0, result.changeCount)
        assertTrue(context.hasPriorRefusal)
        assertEquals(0, Forge1182ToForge1165ValidationPass(context).apply(tempDir).changeCount)
        assertEquals(unchanged, Files.readString(clean))
        assertEquals(original, Files.readString(file))
    }

    private fun source(text: String): Path {
        val file = Files.createDirectories(tempDir.resolve("src/main/java/demo")).resolve("Example.java")
        return Files.writeString(file, "package demo;\n" + text.trimIndent())
    }

    private fun migrate(pair: SdkPair = makeSdkPair()) =
        Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair)).apply(tempDir)

    @Test
    fun savedStateAfterWorldChangeCannotBecomeANewLookup() {
        val file = source("""
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            class Example extends Block {
                BlockState seen;
                public void fallOn(Level w, BlockState state, BlockPos p, Entity e, float dist) { seen = state; }
                void call(Block other, Level w, BlockPos p, Entity e, BlockState replacement) {
                    BlockState saved = w.getBlockState(p);
                    w.setBlockAndUpdate(p, replacement);
                    other.fallOn(w, saved, p, e, 1.0F);
                }
            }
        """)
        val before = Files.readString(file)
        val result = migrate()
        assertTrue(result.errors.any { "fallOn" in it && "saved" in it }, result.toString())
        assertEquals(before, Files.readString(file))
        assertEquals(0, result.changeCount)
    }

    @Test
    fun tagKeysInSiblingScopesDoNotCaptureForeignLocations() {
        val file = source("""
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            class Example {
                void run() {
                    { TagKey<Item> t = null; Object first = t.location(); }
                    { Other t = new Other(); Object second = t.location(); }
                }
            }
            class Other { String location() { return "foreign"; } }
        """)
        val result = migrate()
        assertEquals(0, result.errorCount, result.toString())
        val out = Files.readString(file)
        assertTrue("first = t.getName();" in out && "second = t.location();" in out, out)
    }

    @Test
    fun tagCallsUseSelectedDescriptorAndRefuseUnknownOverloads() {
        val file = source("""
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            class Example {
                TagKey<Item> tag(int n) { return null; }
                Other tag(String s) { return null; }
                Object first() { return tag(1).location(); }
                Object second() { return tag("text").location(); }
            }
            class Other { String location() { return "foreign"; } }
        """)
        val input = Files.readString(file)
        val sdk = makeSdkPair()
        val result = migrate(sdk)
        assertEquals(0, result.errorCount, result.toString())
        val out = Files.readString(file)
        assertTrue("tag(1).getName()" in out && "tag(\"text\").location()" in out, out)
        val ambiguous = input.replace("tag(1)", "tag(unknown())")
        Files.writeString(file, ambiguous)
        val blocked = migrate(sdk)
        assertTrue(blocked.errors.any { "unresolved TagKey overload" in it }, blocked.toString())
        assertEquals(ambiguous, Files.readString(file))
    }

    @Test
    fun rendererObjectSuperIsReplacedAndEveryPathRequiresDispatcher() {
        val sdk = makeSdkPair()
        val file = source("""
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
            import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
            import net.minecraft.world.level.block.entity.BlockEntity;
            abstract class Example implements BlockEntityRenderer<BlockEntity> {
                Example(BlockEntityRendererProvider.Context ctx) { super(); }
            }
        """)
        val input = Files.readString(file)
        val result = migrate(sdk)
        assertEquals(0, result.errorCount, result.toString())
        val out = Files.readString(file)
        assertTrue("super(ctx);" in out && "super();" !in out, out)
        for (ctor in listOf("", "Example() {}", "Example() { this(null); } Example(BlockEntityRendererProvider.Context ctx) {}")) {
            val bad = input.replace("Example(BlockEntityRendererProvider.Context ctx) { super(); }", ctor)
            Files.writeString(file, bad)
            val blocked = migrate(sdk)
            assertTrue(blocked.errors.any { "dispatcher constructor" in it }, blocked.toString())
            assertEquals(bad, Files.readString(file))
        }
    }

    @Test
    fun shortCircuitTemporariesAvoidLocalsAndReferencedFields() {
        val sdk = makeSdkPair()
        for (local in listOf(true, false)) {
            val binding = "Object __mpInst0 = null;"
            val file = source("""
                class Example {
                    ${if (local) "" else binding}
                    Object fetch() { return null; }
                    void run(boolean enabled) {
                        ${if (local) binding else ""}
                        if (enabled && fetch() instanceof String s && !s.isEmpty()) {
                            System.out.println(__mpInst0);
                        }
                    }
                }
            """)
            val result = migrate(sdk)
            assertEquals(0, result.errorCount, result.toString())
            val out = Files.readString(file)
            assertTrue("final Object __mpInst1 = fetch();" in out && "println(__mpInst0);" in out, out)
        }
    }

    @Test
    fun typeVariableTakesPrecedenceOverImportedCheckResult() {
        val file = source("""
            import net.minecraftforge.fml.VersionChecker.CheckResult;
            class Other { String url = "field"; String url() { return "method"; } }
            class Example {
                <CheckResult extends Other> String read(CheckResult x) { return x.url(); }
                String real(CheckResult value) { return value.url(); }
            }
        """)
        val result = migrate()
        assertEquals(0, result.errorCount, result.toString())
        val out = Files.readString(file)
        assertTrue("return x.url();" in out && "return value.url;" in out, out)
    }

    @Test
    fun changesRequiresMatchingMapTypeArgumentsEvenWhenErasureMatches() {
        val file = source("""
            import net.minecraftforge.fml.VersionChecker.CheckResult;
            class Example { Object read(CheckResult x) { return x.changes(); } }
        """)
        val input = Files.readString(file)
        val blocked = migrate(makeSdkPair(changesValue = "java/lang/Integer"))
        assertEquals(1, blocked.refusals.count { it.ruleId == Forge1182SemanticRewriters.RULE_CHECK_RESULT })
        assertEquals(input, Files.readString(file))
        val result = migrate()
        assertEquals(0, result.errorCount, result.toString())
        assertTrue("return x.changes;" in Files.readString(file))
    }

    private fun publicationFault(failAt: String) {
        val first = Files.writeString(tempDir.resolve("first"), "original")
        val generated = tempDir.resolve("generated/second")
        val deleted = Files.writeString(tempDir.resolve("obsolete"), "keep")
        val last = Files.writeString(tempDir.resolve("last"), "last original")
        fun identities() = listOf(first, deleted, last).map {
            Files.readAttributes(it, java.nio.file.attribute.BasicFileAttributes::class.java).fileKey()
        }
        val before = identities()
        val seen = mutableListOf<String>()
        val context = Forge1182BackportSdkContext(makeSdkPair(), deferFlush = true) { path ->
            seen += path.fileName.toString()
            if (seen.last() == failAt) throw java.io.IOException("injected $failAt")
        }
        context.bind(tempDir)
        context.stageWrite(first, "modified")
        context.stageWrite(generated, "created")
        context.stageDelete(deleted)
        context.stageDelete(last)
        val ex = assertThrows(java.io.IOException::class.java) {
            Forge1182ToForge1165ValidationPass(context).apply(tempDir)
        }
        assertEquals("injected $failAt", ex.message)
        assertEquals(if (failAt == "second") 2 else 4, seen.size)
        assertTrue(context.hasPriorRefusal && context.stagedPaths().isEmpty())
        assertEquals("original", Files.readString(first))
        assertEquals("keep", Files.readString(deleted))
        assertEquals("last original", Files.readString(last))
        assertEquals(before, identities())
        assertEquals(setOf(first, deleted, last),
            Files.list(tempDir).use { paths -> paths.filter { !it.fileName.toString().startsWith("sdk-") }.toList().toSet() })
    }

    @Test
    fun publicationRestoresFirstWriteOnSecondWriteFault() = publicationFault("second")

    @Test
    fun publicationRestoresWritesAndDeletesOnFinalDeleteFault() = publicationFault("last")

    @Test
    fun publicationRechecksTheWholePlanBeforeTheFirstWrite() {
        val first = Files.writeString(tempDir.resolve("first"), "first")
        val last = Files.writeString(tempDir.resolve("last"), "last")
        var touched = false
        val context = Forge1182BackportSdkContext(deferFlush = true) { touched = true }
        context.bind(tempDir)
        context.stageWrite(first, "updated")
        context.stageDelete(last)
        Files.writeString(last, "concurrent edit")
        assertThrows(IllegalStateException::class.java) { context.flushStaged() }
        assertFalse(touched)
        assertEquals("first", Files.readString(first))
        assertEquals("concurrent edit", Files.readString(last))
    }

    @Test
    fun gradleDslParserScopesArchivePropertiesMixinBlocksAndLayoutWithoutTouchingCommentsStringsOrExt() {
        val pass = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(makeSdkPair()))

        // Archive properties: ext {}, comments, triple-quoted strings, and artifact(x) {} stay untouched;
        // real Jar/Shadow/artifact-task blocks rewrite cleanly.
        val archiveInput = """
            // classifier = 'commented'
            /* baseName = 'block-comment' */
            def decoy = '''
                classifier = 'triple-quoted'
            '''
            ext {
                classifier = 'server'
                baseName = 'ext-base'
            }
            jar {
                classifier = 'dev'
                baseName 'mod-base'
            }
            publishing {
                publications {
                    mavenJava(MavenPublication) {
                        artifact(reobfArtifact) {
                            classifier = null
                        }
                        artifact sourcesJar {
                            classifier 'sources'
                        }
                    }
                }
            }
        """.trimIndent()
        val archiveOut = pass.rewriteGradle8ArchiveProps(archiveInput)
        assertTrue("// classifier = 'commented'" in archiveOut, archiveOut)
        assertTrue("/* baseName = 'block-comment' */" in archiveOut, archiveOut)
        assertTrue("classifier = 'triple-quoted'" in archiveOut, archiveOut)
        assertTrue("ext {\n    classifier = 'server'\n    baseName = 'ext-base'\n}" in archiveOut, archiveOut)
        assertTrue("jar {\n    archiveClassifier = 'dev'\n    archiveBaseName = 'mod-base'\n}" in archiveOut, archiveOut)
        assertTrue("artifact(reobfArtifact) {\n                classifier = null\n            }" in archiveOut, archiveOut)
        assertTrue("artifact sourcesJar {\n                archiveClassifier = 'sources'\n            }" in archiveOut, archiveOut)

        // Mixin block with nested braces (previously skipped by [^{}]* regex) + comments + interpolated non-literal.
        val mixinBuild = """
            // mixin { config 'commented.json' }
            def fake = "mixin { config 'in-string.json' }"
            mixin {
                debug {
                    verbose = true
                }
                config 'nested_real.json'
                config("parenthesized.json")
                config "${'$'}{dynamic}.json"
            }
        """.trimIndent()
        assertEquals(listOf("nested_real.json", "parenthesized.json"), pass.declaredMixinConfigs(mixinBuild))

        // Commented-out CurseGradle / apply-false Mixin plugins must not be treated as active plugins.
        val pluginComments = """
            plugins {
                id 'net.minecraftforge.gradle' version '5.1.+'
                id 'org.spongepowered.mixin' version '0.7.+' apply false
            }
            // apply plugin: 'com.matthewprenger.cursegradle'
            mixin {
                add sourceSets.main, 'demo.refmap.json'
            }
            tasks.getByName('curseforge').doLast {
                println 'hook'
            }
        """.trimIndent()
        val pluginOut = pass.rewriteBuildGradle(pluginComments)
        assertFalse("annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'" in pluginOut, pluginOut)
        assertTrue("modporterCurseforgeDoLast {" in pluginOut, pluginOut)

        // Layout discovery via shared GradleDslParser: multiline include, nested sourceSets, decoys ignored.
        val multiProj = tempDir.resolve("p101-layout")
        Files.createDirectories(multiProj.resolve("forge/src/custom/java"))
        Files.createDirectories(multiProj.resolve("forge/src/extra/java"))
        Files.createDirectories(multiProj.resolve("forge/src/main/resources"))
        Files.createDirectories(multiProj.resolve("forge/src/gen/resources"))
        Files.writeString(
            multiProj.resolve("settings.gradle"),
            """
            // include ':commented'
            def ignored = "include ':string-decoy'"
            include(
                ':common',
                ':forge'
            )
            """.trimIndent(),
        )
        Files.writeString(
            multiProj.resolve("forge/build.gradle"),
            """
            // ext { srcDirs = ['decoy'] }
            plugins {
                id 'net.minecraftforge.gradle' version '5.1.+'
            }
            ext {
                srcDirs = ['ext-decoy']
            }
            sourceSets {
                main {
                    java {
                        setSrcDirs(['src/custom/java'])
                        srcDirs += ['src/extra/java']
                    }
                    resources {
                        srcDir "${'$'}{projectDir}/src/gen/resources"
                    }
                }
            }
            """.trimIndent(),
        )
        assertEquals(listOf(":common", ":forge"), Forge1182BackportJavaLayout.settingsSubprojects(multiProj))
        assertEquals(multiProj.resolve("forge"), Forge1182BackportJavaLayout.forgeModuleRoot(multiProj))
        assertEquals(
            listOf("forge/src/custom/java", "forge/src/extra/java"),
            Forge1182BackportJavaLayout.sourceRoots(multiProj, includeTests = false, resources = false),
        )
        assertEquals(
            listOf("forge/src/main/resources", "forge/src/gen/resources"),
            Forge1182BackportJavaLayout.sourceRoots(multiProj, includeTests = false, resources = true),
        )
    }

    @Test
    fun unbalancedBuildGradleRefusesFailClosedWithoutDiskWrites() {
        val badProj = tempDir.resolve("p101-unbalanced")
        Files.createDirectories(badProj.resolve("src/main/resources/META-INF"))
        val broken = "minecraft {\n    mappings channel: 'official', version: '1.18.2'\n"
        val buildFile = badProj.resolve("build.gradle")
        val propsFile = badProj.resolve("gradle.properties")
        Files.writeString(buildFile, broken)
        Files.writeString(propsFile, "minecraft_version=1.18.2\n")
        val result = Forge1182ToForge1165GradleBuildPass(Forge1182BackportSdkContext(makeSdkPair())).apply(badProj)
        assertTrue(result.errors.any { "NON_LOSSLESS_FEATURE" in it && "UNCLOSED_BLOCK" in it }, result.errors.toString())
        assertTrue(result.changes.isEmpty(), result.changes.toString())
        assertEquals(broken, Files.readString(buildFile))
        assertEquals("minecraft_version=1.18.2\n", Files.readString(propsFile))
    }

    @Test
    fun traversalAndLinkedParentsCannotReachExternalModuleOrStagedFile() {
        val project = Files.createDirectory(tempDir.resolve("project"))
        val external = Files.createDirectory(tempDir.resolve("external"))
        val sentinel = Files.writeString(external.resolve("build.gradle"), "apply plugin: 'net.minecraftforge.gradle'")
        val layout = Forge1182BackportJavaLayout
        for (id in listOf(":..:external", "../external", "/external", "C:/external", "a::b")) {
            Files.writeString(project.resolve("settings.gradle"), "include '$id'")
            assertThrows(IllegalArgumentException::class.java) { layout.forgeModuleRoot(project) }
        }
        Files.writeString(project.resolve("settings.gradle"), "include ':linked'")
        val linked = Files.createSymbolicLink(project.resolve("linked"), external)
        assertThrows(IllegalArgumentException::class.java) { layout.forgeModuleRoot(project) }
        val ctx = Forge1182BackportSdkContext()
        ctx.bind(project)
        for (path in listOf(sentinel, linked.resolve("build.gradle"), project.resolve("../external/build.gradle"))) {
            assertThrows(IllegalArgumentException::class.java) { ctx.readText(path) }
            assertThrows(IllegalArgumentException::class.java) { ctx.stageWrite(path, "overwritten") }
        }
        assertEquals("apply plugin: 'net.minecraftforge.gradle'", Files.readString(sentinel))
    }

    @Test
    fun publicationRejectsLateLinkedParent() {
        val project = Files.createDirectory(tempDir.resolve("project"))
        val external = Files.createDirectory(tempDir.resolve("external"))
        val ctx = Forge1182BackportSdkContext(deferFlush = true) {
            Files.createSymbolicLink(project.resolve("late"), external)
        }
        ctx.bind(project)
        ctx.stageWrite(project.resolve("late/generated"), "unsafe")
        assertThrows(IllegalArgumentException::class.java) { ctx.flushStaged() }
        assertFalse(Files.exists(external.resolve("generated")))
    }

    @Test
    fun invalidUtf8AndMissingOrBrokenSolverInputsAreRefused() {
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            Forge1182BackportJavaLayout.decodeSource(byteArrayOf(0xff.toByte()))
        }
        val pair = makeSdkPair()
        val ctx = Forge1182BackportSdkContext(pair)
        Files.writeString(pair.source, "corrupt")
        assertTrue(assertThrows(IllegalArgumentException::class.java) { ctx.createSourceSolver(tempDir) }
            .message.orEmpty().contains(pair.source.toString()))
        Files.delete(pair.source)
        assertThrows(IllegalArgumentException::class.java) { ctx.createSourceSolver(tempDir) }
    }

    @Test
    fun incompatibleOverloadsReturnTypesAndStaticnessNeverProveIdentity() {
        val owner = "example.Api"
        fun index(name: String, desc: String, static: Boolean = false) = Forge1182BackportSdkIndex.of(
            buildSyntheticJar(tempDir.resolve("$name.jar"), listOf(owner to classBytes(owner,
                methods = listOf("call" to desc), staticMethods = if (static) setOf("call") else emptySet()))))
        val source = index("source", "(I)V")
        val mappings = Forge1182ToForge1165Mappings.INSTANCE
        for (target in listOf(index("param", "(J)V"), index("result", "(I)I"), index("static", "(I)V", true))) {
            assertNull(mappings.mapMethodByArity(owner, "call", 1, source, target))
            assertNull(mappings.mapMethodAnyArity(owner, "call", source, target))
            assertNull(mappings.selectorTarget(owner, "call", "(I)V", source, target))
        }
        assertEquals("call", mappings.mapMethodByArity(owner, "call", 1, source, index("exact", "(I)V")))
    }

    @Test
    fun descriptorlessInjectionCannotBorrowAnUnrelatedOverload() {
        val dir = Files.createDirectories(tempDir.resolve("src/main/java/demo"))
        val source = """
            package demo;
            import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(ServerSelectionList.class)
            class Unsafe {
                @Inject(method = "updateOnlineServers", at = @At("HEAD"))
                private void hook(CallbackInfo ci) {}
            }
        """.trimIndent()
        val input = Files.writeString(dir.resolve("Unsafe.java"), source)
        val result = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(makeSdkPair())).apply(tempDir)
        assertTrue(result.errors.any { "requires a JVM descriptor" in it }, result.errors.toString())
        assertEquals(source, Files.readString(input))
    }

    @Test
    fun packRequiresReviewedIntegerFormatsBeforeEditing() {
        val pass = Forge1182ToForge1165ResourcePass(Forge1182BackportSdkContext())
        for (fields in listOf("", "\"pack_format\":7,\"pack_format\":8", "\"pack_format\":\"8\"", "\"pack_format\":true", "\"pack_format\":7",
            "\"pack_format\":8,\"forge:data_pack_format\":8", "\"pack_format\":8,\"forge:resource_pack_format\":null",
            "\"pack_format\":8,\"forge:data_pack_format\":\"9\"")) {
            val source = """{"pack":{$fields}}"""
            val (result, error) = pass.rewritePackMcmeta(source)
            assertNotNull(error, source)
            assertEquals(source, result)
        }
    }

    @Test
    fun sharedContextAcceptsOnlyTheDeclaredForgeModuleAndStandalonePassesRebind() {
        val module = Files.createDirectory(tempDir.resolve("forge"))
        val unrelated = Files.createDirectory(tempDir.resolve("other"))
        Files.writeString(tempDir.resolve("settings.gradle"), "include ':forge'")
        Files.writeString(module.resolve("build.gradle"), "apply plugin: 'net.minecraftforge.gradle'")
        val shared = Forge1182BackportSdkContext(deferFlush = true)
        shared.bind(tempDir)
        shared.bind(module)
        assertThrows(IllegalArgumentException::class.java) { shared.bind(unrelated) }
        val standalone = Forge1182ToForge1165ResourcePass(Forge1182BackportSdkContext(makeSdkPair()))
        assertTrue(standalone.analyze(module).errors.isEmpty())
        assertTrue(standalone.analyze(unrelated).errors.isEmpty())
    }

    @Test
    fun authoredOverlayBridgeCollisionLeavesWholeProjectUntouched() {
        val sdk = makeSdkPair()
        val project = Files.createDirectory(tempDir.resolve("project"))
        val dir = Files.createDirectories(project.resolve("src/main/java/demo"))
        Files.writeString(dir.resolve("ModPorterOverlayBridge.java"),
            "package demo; public class ModPorterOverlayBridge { int authored; }")
        Files.writeString(dir.resolve("Hud.java"), """
            package demo;
            import net.minecraftforge.client.gui.OverlayRegistry;
            class Hud {
                private OverlayRegistry.OverlayEntry stored;
                boolean visible() { return stored.isEnabled(); }
            }
        """.trimIndent())
        Files.writeString(dir.resolve("Other.java"), "package demo; import net.minecraft.core.BlockPos; class Other { BlockPos pos; }")
        fun snapshot() = Files.walk(project).use { stream ->
            stream.toList().associateWith { if (Files.isRegularFile(it)) sha256(it) else "directory" }
        }
        val before = snapshot()
        val result = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(sdk)).apply(project)
        assertTrue(result.errors.any { "authored overlay bridge" in it }, result.toString())
        assertEquals(0, result.changeCount)
        assertEquals(before, snapshot())
    }

    @Test
    fun injectorSelectorsMustBeCompletelyLiteral() {
        val sdk = makeSdkPair()
        for ((method, at) in listOf(
            "TARGET" to "@At(\"HEAD\")",
            "{\"updateFallFlying()V\", TARGET}" to "@At(\"HEAD\")",
            "{}" to "@At(\"HEAD\")",
            "\"updateFallFlying()V\"" to "@At(value = \"INVOKE\", target = CALL)",
        )) {
            val file = source("""
                import net.minecraft.world.entity.LivingEntity;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.Inject;
                import org.spongepowered.asm.mixin.injection.At;
                import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                @Mixin(LivingEntity.class)
                class Example {
                    static final String TARGET = "updateFallFlying()V";
                    static final String CALL = "Lnet/minecraft/world/entity/LivingEntity;setSharedFlag(IZ)V";
                    @Inject(method = $method, at = $at)
                    void hook(CallbackInfo ci) {}
                }
            """)
            val before = sha256(file)
            val result = migrate(sdk)
            assertTrue(result.errors.any { "literal" in it }, result.toString())
            assertEquals(before, sha256(file))
        }
    }

    @Test
    fun shadowCallRenamingUsesTheResolvedDeclaration() {
        val file = source("""
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            @Mixin(Entity.class)
            abstract class Example {
                @Shadow abstract void setSharedFlag(int bit, boolean state);
                void setSharedFlag(String local, boolean state) {}
                void use() {
                    this.setSharedFlag(1, true);
                    setSharedFlag("local", false);
                }
            }
        """)
        val result = migrate()
        assertEquals(0, result.errorCount, result.toString())
        val out = Files.readString(file)
        assertTrue("this.setFlag(1, true);" in out, out)
        assertTrue("setSharedFlag(\"local\", false);" in out, out)
        assertTrue("void setSharedFlag(String local, boolean state)" in out, out)
    }

    @Test
    fun qualifiedShadowCallsAndReferencesFollowOnlyTheirOwnDeclaration() {
        val file = source("""
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            @Mixin(Entity.class)
            abstract class Example {
                interface Flags { void apply(int bit, boolean state); }
                interface Text { void apply(String value, boolean state); }
                @Shadow abstract void setSharedFlag(int bit, boolean state);
                void setSharedFlag(String value, boolean state) {}
                void use(Example other, Unrelated external) {
                    other.setSharedFlag(1, true);
                    other.setSharedFlag("text", true);
                    external.setSharedFlag(1, true);
                    Flags shadow = other::setSharedFlag;
                    Text local = other::setSharedFlag;
                    Flags unrelated = external::setSharedFlag;
                }
            }
            class Unrelated { void setSharedFlag(int bit, boolean state) {} }
        """)
        val result = migrate()
        assertEquals(0, result.errorCount, result.toString())
        val out = Files.readString(file)
        assertTrue("void setFlag(int bit, boolean state)" in out, out)
        assertTrue("other.setFlag(1, true);" in out, out)
        assertTrue("other.setSharedFlag(\"text\", true);" in out, out)
        assertTrue("external.setSharedFlag(1, true);" in out, out)
        assertTrue("Flags shadow = other::setFlag;" in out, out)
        assertTrue("Text local = other::setSharedFlag;" in out, out)
        assertTrue("Flags unrelated = external::setSharedFlag;" in out, out)
    }

    private val shadowExample = """
        import net.minecraft.world.entity.Entity;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.Shadow;
        @Mixin(Entity.class)
        abstract class Example {
            @Shadow abstract void setSharedFlag(int bit, boolean state);
        }
    """.trimIndent()

    private val shadowCaller = """
        class Caller {
            interface Flags { void apply(int bit, boolean state); }
            void use(Example other, Unrelated unrelated) {
                other.setSharedFlag(1, true);
                Flags ref = other::setSharedFlag;
                unrelated.setSharedFlag(1, true);
                Flags local = unrelated::setSharedFlag;
            }
        }
        class Unrelated { void setSharedFlag(int bit, boolean state) {} }
    """.trimIndent()

    private fun assertShadowCallerMigrated(declaration: Path, caller: Path) {
        val result = migrate()
        assertEquals(0, result.errorCount, result.toString())
        assertTrue("void setFlag(int bit, boolean state)" in Files.readString(declaration))
        val out = Files.readString(caller)
        assertTrue("other.setFlag(1, true);" in out, out)
        assertTrue("Flags ref = other::setFlag;" in out, out)
        assertTrue("unrelated.setSharedFlag(1, true);" in out, out)
        assertTrue("Flags local = unrelated::setSharedFlag;" in out, out)
    }

    @Test
    fun siblingClassShadowCallsAndReferencesFollowTheirDeclaration() {
        val file = source("$shadowExample\n$shadowCaller")
        assertShadowCallerMigrated(file, file)
    }

    @Test
    fun separateFileShadowCallerIsPublishedEvenWhenSortedBeforeDeclaration() {
        val file = source(shadowExample)
        val caller = Files.writeString(file.resolveSibling("Caller.java"), "package demo;\n$shadowCaller")
        assertShadowCallerMigrated(file, caller)
    }

    @Test
    fun shadowCallerOutsideMigratedSourcesBlocksAllWrites() {
        val file = source(shadowExample)
        val tests = Files.createDirectories(tempDir.resolve("src/test/java/demo"))
        val caller = Files.writeString(tests.resolve("Caller.java"),
            "package demo; class Caller { void use(Example other) { other.setSharedFlag(1, true); } }")
        val before = listOf(sha256(file), sha256(caller))
        val result = migrate()
        assertTrue(result.errors.any { "Caller.java" in it && "AMBIGUOUS_TARGET" in it }, result.toString())
        assertEquals(before, listOf(sha256(file), sha256(caller)))
    }

    @Test
    fun unresolvedSeparateFileShadowCallerBlocksAllWrites() {
        val file = source(shadowExample)
        val caller = Files.writeString(file.resolveSibling("Caller.java"),
            "package demo; class Caller { void use(Example other) { other.setSharedFlag(1); } }")
        val before = listOf(sha256(file), sha256(caller))
        val result = migrate()
        assertTrue(result.errors.any { "Caller.java" in it && "AMBIGUOUS_TARGET" in it }, result.toString())
        assertEquals(before, listOf(sha256(file), sha256(caller)))
    }

    @Test
    fun unresolvedQualifiedShadowUsagesBlockTheWholeRename() {
        val sdk = makeSdkPair()
        for (usage in listOf("other.setSharedFlag(1);", "MissingFunctionalInterface ref = other::setSharedFlag;")) {
            val file = source("""
                import net.minecraft.world.entity.Entity;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.Shadow;
                @Mixin(Entity.class)
                abstract class Example {
                    @Shadow abstract void setSharedFlag(int bit, boolean state);
                    void use(Example other) {
                        other.setSharedFlag(1, true);
                        $usage
                    }
                }
            """)
            val before = sha256(file)
            val result = migrate(sdk)
            assertTrue(result.errors.any { "AMBIGUOUS_TARGET" in it }, result.toString())
            assertEquals(before, sha256(file))
        }
    }

    @Test
    fun unboundShadowReferencesCannotBeRenamedByIdentifier() {
        val file = source("""
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            @Mixin(Entity.class)
            abstract class Example {
                @Shadow abstract void setSharedFlag(int bit, boolean state);
                void setSharedFlag(String local, boolean state) {}
                MissingFunctionalInterface use() { return this::setSharedFlag; }
            }
        """)
        val before = sha256(file)
        val result = migrate()
        assertTrue(result.errors.any { "AMBIGUOUS_TARGET" in it }, result.toString())
        assertEquals(before, sha256(file))
    }

    @Test
    fun missingSdkOverrideCallAndReferenceAreExplicitRefusals() {
        val file = source("""
            import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
            abstract class Example extends SelectWorldScreen {
                @Override public void onlyIn1182Method() {}
                void run(SelectWorldScreen s) {
                    s.onlyIn1182Method();
                    java.util.function.Consumer<SelectWorldScreen> reference = SelectWorldScreen::onlyIn1182Method;
                }
            }
        """)
        val before = sha256(file)
        val result = migrate()
        val refused = result.refusals.map { it.ruleId }.toSet()
        assertTrue(Forge1182ToForge1165TypedApiPass.RULE_OVERRIDE_RENAME in refused, result.toString())
        assertTrue(Forge1182ToForge1165TypedApiPass.RULE_METHOD_RENAME in refused, result.toString())
        assertTrue(Forge1182ToForge1165TypedApiPass.RULE_METHOD_REF_RENAME in refused, result.toString())
        assertEquals(before, sha256(file))
    }

    @Test
    fun verifiedMcpIdentityCannotBeReplacedWithAnSrgOnlyMethod() {
        val owner = "net.minecraft.client.gui.screens.multiplayer.ServerSelectionList"
        val target = "net.minecraft.client.gui.screen.ServerSelectionList"
        val list = "net.minecraft.client.multiplayer.ServerList"
        val desc = "(Lnet/minecraft/client/multiplayer/ServerList;)V"
        fun index(file: String, type: String, method: String) = Forge1182BackportSdkIndex.of(
            buildSyntheticJar(tempDir.resolve(file), listOf(
                type to classBytes(type, methods = listOf(method to desc)), list to classBytes(list))))
        val mappings = Forge1182ToForge1165Mappings.INSTANCE
        val source = index("source.jar", owner, "updateOnlineServers")
        val bad = index("srg.jar", target, "func_148195_a")
        val good = index("mcp.jar", target, "updateOnlineServers")
        assertNull(mappings.selectorTarget(owner, "updateOnlineServers", desc, source, bad))
        assertEquals("updateOnlineServers", mappings.selectorTarget(owner, "updateOnlineServers", desc, source, good)?.name)
    }
}
