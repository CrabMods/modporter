package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import kotlin.io.path.readText

/** Carry the actual 1.21.1 player to the corresponding 26.1.2 vanilla model animation invocation. */
internal class Neo2612CreateSkyhook(
    private val project: Path,
    private val mixins: Neo2612GeneratedMixins,
    private val targetPonderPinned: Boolean
) {
    private val snapshot = Neo2612CreateSourceSnapshot()

    fun replacement(unit: CompilationUnit, before: String): String? {
        val owner = unit.types.singleOrNull()?.fullyQualifiedName?.orElse(null)
        if ((owner != MODEL_MIXIN && owner != POSE_OWNER) || !targetPonderPinned || !snapshot.matches(project)) return null
        return if (owner == MODEL_MIXIN) {
            val config = Json.parseToJsonElement(project.resolve("src/main/resources/create.mixins.json").readText()).jsonObject
            require(config.getValue("package").jsonPrimitive.content == "com.simibubi.create.foundation.mixin" &&
                config.getValue("client").jsonArray.count { it.jsonPrimitive.content == "client.HumanoidModelMixin" } == 1) {
                "The Create skyhook pose must be registered once on the client"
            }
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                "CreateSkyhookAvatarCapture", template("CreateSkyhookAvatarCapture"),
                "net.minecraft.client.renderer.entity.player.AvatarRenderer", "net/minecraft/client/renderer/entity/player/AvatarRenderer.java",
                "2cb94bed47c1d4ee83e4213e0adebab20eb0b61de031f91317f7183eaf66f7ee",
                Neo2612GeneratedMixins.Side.CLIENT, family = "Create skyhook pose player capture"
            ))
            template("CreateSkyhookHumanoidMixin")
        } else {
            // These methods operate on native parts of the vanilla model. Keep every original pose statement.
            require(before.contains("public class PlayerSkyhookRenderer {") &&
                before.contains("import net.createmod.catnip.animation.AnimationTickHolder;") &&
                before.contains("import net.createmod.catnip.math.AngleHelper;"))
            before.replace("import net.createmod.catnip.animation.AnimationTickHolder;",
                "import net.createmod.catnip.api.client.animation.AnimationTickHolder;")
                .replace("import net.createmod.catnip.math.AngleHelper;", "import net.createmod.catnip.api.math.AngleHelper;")
                .replace("public class PlayerSkyhookRenderer {", """
                    public class PlayerSkyhookRenderer {
                        public static final net.minecraft.util.context.ContextKey<net.minecraft.client.player.AbstractClientPlayer> SKYHOOK_PLAYER =
                            new net.minecraft.util.context.ContextKey<>(net.minecraft.resources.Identifier.fromNamespaceAndPath("create", "skyhook_player"));
                """.trimIndent())
        }
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    companion object {
        const val RULE = "neo2612-create-skyhook-native-pose"
        private const val MODEL_MIXIN = "com.simibubi.create.foundation.mixin.client.HumanoidModelMixin"
        private const val POSE_OWNER = "com.simibubi.create.foundation.render.PlayerSkyhookRenderer"
    }
}
