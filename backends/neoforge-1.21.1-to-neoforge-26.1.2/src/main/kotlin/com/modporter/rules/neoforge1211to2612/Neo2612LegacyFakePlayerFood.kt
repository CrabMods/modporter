package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import java.nio.file.Path

/** Preserve a fake player's owner identity, connection dispatch and food callback. */
internal class Neo2612LegacyFakePlayerFood(
    private val project: Path,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity" }
    private val markerSimple = "LegacyFakePlayerFoodConsumer"
    private val markerFqn get() = "$pkg.$markerSimple"
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (type.isInterface) return emptyList()
        val isFakePlayer = runCatching {
            type.resolve().allAncestors.any { it.qualifiedName == "net.neoforged.neoforge.common.util.FakePlayer" }
        }.getOrDefault(false)
        if (!isFakePlayer) return emptyList()

        val profile = type.members.filterIsInstance<ClassOrInterfaceDeclaration>().singleOrNull { decl ->
            decl.extendedTypes.singleOrNull()?.nameAsString == "GameProfile" &&
                decl.getMethodsByName("getName").singleOrNull()?.toString()?.contains("UsernameCache.getLastKnownUsername(") == true
        } ?: return emptyList()

        val ctorCall = type.constructors.singleOrNull()?.findAll(ExplicitConstructorInvocationStmt::class.java)?.singleOrNull()
            ?: return emptyList()
        if (ctorCall.isThis || ctorCall.arguments.size != 2) return emptyList()
        val profileInit = ctorCall.getArgument(1) as? ObjectCreationExpr ?: return emptyList()
        if (profileInit.type.nameAsString != profile.nameAsString || profileInit.arguments.size != 3) return emptyList()
        val fallbackIdExpr = profileInit.getArgument(0).toString()
        val fallbackNameExpr = profileInit.getArgument(1).toString()
        val ownerParamExpr = profileInit.getArgument(2).toString()

        val network = type.getFieldByName("NETWORK_MANAGER").orElse(null)?.variables?.singleOrNull() ?: return emptyList()
        val connection = network.initializer.orElse(null) as? ObjectCreationExpr ?: return emptyList()
        if (network.typeAsString != "Connection" || connection.type.nameAsString != "Connection" ||
            connection.arguments.map(Any::toString) != listOf("PacketFlow.CLIENTBOUND")) return emptyList()

        val listener = type.members.filterIsInstance<ClassOrInterfaceDeclaration>().singleOrNull { decl ->
            val sends = decl.getMethodsByName("send")
            sends.size == 2 && sends.all { it.body.map { b -> b.statements.isEmpty() }.orElse(false) } &&
                sends.count { it.parameters.size == 2 && it.getParameter(1).typeAsString == "PacketSendListener" } == 1
        } ?: return emptyList()
        val completion = listener.getMethodsByName("send").single { it.parameters.size == 2 }.getParameter(1)

        val food = type.getMethodsByName("eat").singleOrNull() ?: return emptyList()
        val canEat = type.getMethodsByName("canEat").singleOrNull() ?: return emptyList()
        if (food.body.orElse(null)?.statements?.map(Any::toString) != listOf("stack.shrink(1);", "return stack;") ||
            canEat.body.orElse(null)?.statements?.singleOrNull()?.toString() != "return false;") return emptyList()

        used = true
        registerFoodHook()
        return listOf({
            type.addImplementedType(markerFqn)
            ctorCall.setArgument(1, StaticJavaParser.parseExpression(
                "new GameProfile($ownerParamExpr == null ? $fallbackIdExpr : $ownerParamExpr, modporterOwnerName($ownerParamExpr))"))
            network.setType("net.minecraft.network.Connection")
            connection.setType("net.minecraft.network.Connection")
            completion.setType("io.netty.channel.ChannelFutureListener")
            check(profile.remove())
            check(food.remove())
            unit.imports.removeIf { it.nameAsString in RETIRED_IMPORTS }
            for (member in listOf(
                """
                    private static String modporterOwnerName(@Nullable UUID owner) {
                        String name = owner == null ? null : UsernameCache.getLastKnownUsername(owner);
                        return name == null ? $fallbackNameExpr : name;
                    }
                """.trimIndent(),
                """
                    @Override public GameProfile getGameProfile() {
                        GameProfile initial = super.getGameProfile();
                        if (owner == null) return initial;
                        String name = modporterOwnerName(owner);
                        return name.equals(initial.name()) ? initial : new GameProfile(initial.id(), name, initial.properties());
                    }
                """.trimIndent(),
                "@Override public Component getName() { return Component.literal(getGameProfile().name()); }",
                "@Override public String getPlainTextName() { return getGameProfile().name(); }",
                "@Override public net.minecraft.server.players.NameAndId nameAndId() { return new net.minecraft.server.players.NameAndId(getGameProfile()); }",
                "@Override public boolean isInvulnerableTo(ServerLevel level, DamageSource source) { return true; }"
            )) type.addMember(StaticJavaParser.parseBodyDeclaration(member))
        })
    }

    fun generated(): Map<Path, String> = if (used) mapOf(
        project.resolve("src/main/java/${markerFqn.replace('.', '/')}.java") to """
            // SPDX-License-Identifier: Apache-2.0
            package $pkg;

            /** Marker for legacy fake-player subclasses whose 1.21.1 eat override consumed food in one tick. */
            public interface $markerSimple {}
        """.trimIndent()
    ) else emptyMap()

    private fun registerFoodHook() {
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFakePlayerFoodFinish.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@MARKER_FQN@", markerFqn)
            .replace("@MARKER@", markerSimple)
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyFakePlayerFoodFinish", source, "net.minecraft.world.item.Item", "net/minecraft/world/item/Item.java",
            "ef86298f06ad1b1db649e668d1eedaa7a703a07f2cab154994f3df76086f6885",
            family = "Legacy fake player food finish"
        ))
    }

    private companion object {
        val RETIRED_IMPORTS = setOf("java.util.Objects", "net.minecraft.network.Connection", "net.minecraft.network.PacketSendListener")
    }
}
