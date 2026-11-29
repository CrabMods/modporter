package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import java.nio.file.Path

/** Preserve the source deployer's owner identity, connection dispatch and food callback. */
internal class Neo2612CreateDeployer(
    private val project: Path,
    private val enabled: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (type.fullyQualifiedName.orElse("") != OWNER) return emptyList()
        val profile = type.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "DeployerGameProfile" }
        require(profile.extendedTypes.single().nameAsString == "GameProfile" &&
            profile.getMethodsByName("getName").single().toString().contains("UsernameCache.getLastKnownUsername(owner)"))
        val constructor = type.constructors.single().findAll(ExplicitConstructorInvocationStmt::class.java).single()
        require(!constructor.isThis && constructor.arguments.map(Any::toString) ==
            listOf("world", "new DeployerGameProfile(fallbackID, \"Deployer\", owner)"))
        val network = type.getFieldByName("NETWORK_MANAGER").orElseThrow().variables.single()
        val connection = network.initializer.orElseThrow() as ObjectCreationExpr
        require(network.typeAsString == "Connection" && connection.type.nameAsString == "Connection" &&
            connection.arguments.map(Any::toString) == listOf("PacketFlow.CLIENTBOUND"))
        val listener = type.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "FakePlayNetHandler" }
        val send = listener.getMethodsByName("send")
        require(send.size == 2 && send.all { it.body.orElseThrow().statements.isEmpty() })
        val completion = send.single { it.parameters.size == 2 }.getParameter(1)
        require(completion.typeAsString == "PacketSendListener")
        val food = type.getMethodsByName("eat").single()
        require(food.body.orElseThrow().statements.map(Any::toString) == listOf("stack.shrink(1);", "return stack;") &&
            type.getMethodsByName("canEat").single().body.orElseThrow().statements.single().toString() == "return false;")
        registerFoodHook()
        return listOf({
            constructor.setArgument(1, StaticJavaParser.parseExpression(
                "new GameProfile(owner == null ? fallbackID : owner, modporterOwnerName(owner))"))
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
                        return name == null ? "Deployer" : name;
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

    private fun registerFoodHook() {
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyDeployerFoodFinish.java.template"))
            .bufferedReader().use { it.readText() }
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyDeployerFoodFinish", source, "net.minecraft.world.item.Item", "net/minecraft/world/item/Item.java",
            "ef86298f06ad1b1db649e668d1eedaa7a703a07f2cab154994f3df76086f6885",
            family = "Create deployer food finish"
        ))
    }

    private companion object {
        const val OWNER = "com.simibubi.create.content.kinetics.deployer.DeployerFakePlayer"
        val RETIRED_IMPORTS = setOf("java.util.Objects", "net.minecraft.network.Connection", "net.minecraft.network.PacketSendListener")
    }
}
