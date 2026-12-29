package com.modporter.rules.forge189to1710

import com.modporter.registry.SdkPair
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import java.io.DataInputStream
import java.nio.file.Path
import java.util.zip.ZipFile

/** Read class files, never load mod code or consult the host classpath. */
internal object SdkSurface {
    private fun descriptor(owner: String) = "L" + owner.replace('.', '/') + ";"

    private fun read(side: String, jar: Path, libraries: List<Path>, owners: Set<String>): Map<String, ClassFile> {
        val paths = owners.associateBy { it.replace('.', '/') + ".class" }
        val result = mutableMapOf<String, ClassFile>()
        for ((index, file) in (listOf(jar) + libraries).withIndex()) {
            try {
                ZipFile(file.toFile()).use { zip ->
                    for (entry in zip.entries()) {
                        val owner = paths[entry.name] ?: continue
                        requireInput(file == jar && owner !in result) { "Ambiguous SDK owner $owner" }
                        val type = zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
                        requireInput(type.name == owner && AccessFlag.isPublic(type.accessFlags)) { "Wrong SDK owner $owner" }
                        result[owner] = type
                    }
                }
            } catch (e: InvalidInput) {
                throw e
            } catch (e: Exception) {
                val artifact = if (index == 0) "$side SDK" else "$side classpath[${index - 1}]"
                throw Unsupported(Rule.SDK, 1, "Cannot read $artifact archive", e)
            }
        }
        requireInput(result.keys == owners) { "Missing SDK owners: ${owners - result.keys}" }
        return result
    }

    private fun ClassFile.method(member: String, desc: String) {
        requireInput(methods.count { it.name == member && it.descriptor == desc &&
            AccessFlag.isPublic(it.accessFlags) && it.accessFlags and AccessFlag.STATIC == 0 } == 1) {
            "Missing or ambiguous public instance method $name#$member$desc"
        }
    }

    private fun ClassFile.field(member: String, desc: String, flags: Int) {
        val mask = flags or AccessFlag.STATIC or AccessFlag.ENUM
        requireInput(fields.count { it.name == member && it.descriptor == desc &&
            it.accessFlags and mask == flags } == 1) { "Unproven SDK field $name#$member $desc" }
    }

    private fun ClassFile.staticMethod(member: String, desc: String) {
        requireInput(methods.count { it.name == member && it.descriptor == desc &&
            AccessFlag.isPublic(it.accessFlags) && it.accessFlags and AccessFlag.STATIC != 0 } == 1) {
            "Missing or ambiguous public static method $name#$member$desc"
        }
    }

    fun verifyKeyInput(sdk: SdkPair) {
        for (source in listOf(true, false)) {
            val prefix = if (source) FML else LEGACY
            val player = if (source) PLAYER else OLD_PLAYER
            val bus = "$prefix.common.eventhandler.EventBus"
            val handler = "$prefix.common.FMLCommonHandler"
            val input = "$prefix.common.gameevent.InputEvent"
            val key = "$input\$KeyInputEvent"
            val modHandler = "$prefix.common.Mod\$EventHandler"
            val subscribe = "$prefix.common.eventhandler.SubscribeEvent"
            val init = "$prefix.common.event.FMLInitializationEvent"
            val base = "net.minecraft.entity.player.EntityPlayer"
            val caps = "net.minecraft.entity.player.PlayerCapabilities"
            val owners = setOf(bus, handler, input, key, modHandler, subscribe, init, FORGE, CLIENT, player, base, caps)
            val classes = if (source) read("source", sdk.source, sdk.sourceClasspath, owners)
                else read("target", sdk.target, sdk.targetClasspath, owners)
            for (marker in listOf(modHandler, subscribe))
                requireInput(classes.getValue(marker).accessFlags and AccessFlag.ANNOTATION != 0) {
                    "Expected event annotation $marker"
                }
            requireInput(classes.getValue(key).superclass == input &&
                classes.getValue(input).superclass == "$prefix.common.eventhandler.Event" &&
                classes.getValue(init).superclass == "$prefix.common.event.FMLStateEvent") {
                "Unexpected event hierarchy"
            }
            classes.getValue(bus).method("register", "(Ljava/lang/Object;)V")
            classes.getValue(handler).staticMethod("instance", "()${descriptor(handler)}")
            classes.getValue(handler).method("bus", "()${descriptor(bus)}")
            classes.getValue(FORGE).field("EVENT_BUS", descriptor(bus), AccessFlag.PUBLIC or AccessFlag.STATIC)
            classes.getValue(CLIENT).staticMethod("getMinecraft", "()${descriptor(CLIENT)}")
            classes.getValue(CLIENT).field("thePlayer", descriptor(player), AccessFlag.PUBLIC)
            classes.getValue(player).method("sendChatMessage", "(Ljava/lang/String;)V")
            classes.getValue(base).field("capabilities", descriptor(caps), AccessFlag.PUBLIC)
            classes.getValue(caps).field("isCreativeMode", "Z", AccessFlag.PUBLIC)
        }
    }

    fun verifyClientListener(sdk: SdkPair) {
        for (source in listOf(true, false)) {
            val prefix = if (source) FML else LEGACY
            val modOwner = if (source) MOD else OLD_MOD
            val stateEvent = "$prefix.common.event.FMLStateEvent"
            val side = "$prefix.relauncher.Side"
            val sideOnly = "$prefix.relauncher.SideOnly"
            val tick = "$prefix.common.gameevent.TickEvent"
            val clientTick = "$tick\$ClientTickEvent"
            val phase = "$tick\$Phase"
            val clientReg = "$prefix.client.registry.ClientRegistry"
            val overlay = RENDER_OVERLAY
            val overlayPost = "$overlay\$Post"
            val elemType = "$overlay\$ElementType"
            val font = "net.minecraft.client.gui.FontRenderer"
            val screen = "net.minecraft.client.gui.GuiScreen"
            val entity = "net.minecraft.entity.Entity"
            val owners = setOf(
                modOwner, stateEvent, side, sideOnly, tick, clientTick, phase, clientReg,
                overlay, overlayPost, elemType, CLIENT, font, screen, KEY_BINDING, GAME_SETTINGS, entity
            )
            val classes = if (source) read("source", sdk.source, sdk.sourceClasspath, owners)
                else read("target", sdk.target, sdk.targetClasspath, owners)
            requireInput(classes.getValue(sideOnly).accessFlags and AccessFlag.ANNOTATION != 0) {
                "Expected SideOnly annotation $sideOnly"
            }
            classes.getValue(modOwner).method("acceptableRemoteVersions", "()Ljava/lang/String;")
            classes.getValue(stateEvent).method("getSide", "()${descriptor(side)}")
            classes.getValue(side).field("CLIENT", descriptor(side), AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.FINAL or AccessFlag.ENUM)
            requireInput(classes.getValue(clientTick).superclass == tick &&
                classes.getValue(tick).superclass == "$prefix.common.eventhandler.Event") {
                "Unexpected TickEvent hierarchy"
            }
            classes.getValue(phase).field("START", descriptor(phase), AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.FINAL or AccessFlag.ENUM)
            classes.getValue(clientReg).staticMethod("registerKeyBinding", "(${descriptor(KEY_BINDING)})V")
            classes.getValue(overlayPost).let {
                requireInput(it.superclass == overlay) { "Unexpected RenderGameOverlayEvent.Post hierarchy" }
            }
            classes.getValue(elemType).field("ALL", descriptor(elemType), AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.FINAL or AccessFlag.ENUM)
            classes.getValue(CLIENT).field(if (source) "fontRendererObj" else "fontRenderer", descriptor(font), AccessFlag.PUBLIC)
            classes.getValue(CLIENT).field("currentScreen", descriptor(screen), AccessFlag.PUBLIC)
            classes.getValue(CLIENT).field("gameSettings", descriptor(GAME_SETTINGS), AccessFlag.PUBLIC)
            classes.getValue(font).method("drawStringWithShadow", if (source) "(Ljava/lang/String;FFI)I" else "(Ljava/lang/String;III)I")
            classes.getValue(GAME_SETTINGS).field("keyBindSprint", descriptor(KEY_BINDING), AccessFlag.PUBLIC)
            classes.getValue(GAME_SETTINGS).field("showDebugInfo", "Z", AccessFlag.PUBLIC)
            classes.getValue(GAME_SETTINGS).staticMethod("isKeyDown", "(${descriptor(KEY_BINDING)})Z")
            classes.getValue(KEY_BINDING).staticMethod("setKeyBindState", "(IZ)V")
            classes.getValue(KEY_BINDING).method("getKeyCode", "()I")
            classes.getValue(KEY_BINDING).method("isPressed", "()Z")
            classes.getValue(entity).method("isSprinting", "()Z")
        }
    }

    fun verify(sdk: SdkPair) {
        val common = setOf(WORLD, BLOCK, BLOCKS)
        val src = read("source", sdk.source, sdk.sourceClasspath, common + setOf(MOD, POSITION, STATE, FACING))
        val dst = read("target", sdk.target, sdk.targetClasspath, common + setOf(OLD_MOD, DIRECTION))
        val pos = descriptor(POSITION)
        val state = descriptor(STATE)
        val block = descriptor(BLOCK)
        src.getValue(POSITION).method("<init>", "(III)V")
        for ((op, result) in coordinateCalls) {
            src.getValue(WORLD).method(op, "($pos)$result")
            dst.getValue(WORLD).method(op, "(III)$result")
        }
        src.getValue(WORLD).method("getBlockState", "($pos)$state")
        src.getValue(WORLD).method("setBlockState", "($pos${state}I)Z")
        src.getValue(STATE).method("getBlock", "()$block")
        src.getValue(BLOCK).method("getStateFromMeta", "(I)$state")
        src.getValue(BLOCK).method("getMetaFromState", "($state)I")
        dst.getValue(WORLD).method("getBlock", "(III)$block")
        dst.getValue(WORLD).method("setBlock", "(III${block}II)Z")
        val constant = AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.FINAL
        for (side in listOf(src, dst)) {
            side.getValue(BLOCKS).field("wool", block, constant)
        }
        for (type in listOf(src.getValue(MOD), dst.getValue(OLD_MOD))) {
            requireInput(type.accessFlags and AccessFlag.ANNOTATION != 0) { "Expected FML annotation" }
            for (key in listOf("modid", "name", "version", "acceptedMinecraftVersions"))
                type.method(key, "()Ljava/lang/String;")
        }
        for (type in listOf(src.getValue(FACING), dst.getValue(DIRECTION))) {
            requireInput(type.accessFlags and AccessFlag.ENUM != 0 && type.superclass == "java.lang.Enum") {
                "Expected SDK enum ${type.name}"
            }
        }
        for (face in sharedFaces) {
            src.getValue(FACING).field(face, descriptor(FACING), constant or AccessFlag.ENUM)
            dst.getValue(DIRECTION).field(face, descriptor(DIRECTION), constant or AccessFlag.ENUM)
        }
        for ((getter, field) in offsets) {
            src.getValue(FACING).method(getter, "()I")
            dst.getValue(DIRECTION).field(field, "I", AccessFlag.PUBLIC or AccessFlag.FINAL)
        }
    }
}
