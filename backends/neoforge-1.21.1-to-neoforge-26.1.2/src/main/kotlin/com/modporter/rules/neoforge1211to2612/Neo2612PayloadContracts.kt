package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * Bidirectional payload registration (NeoForge `network/registration/PayloadRegistrar.java`).
 *
 * In 1.21.1 `playBidirectional`/`configurationBidirectional`/`commonBidirectional(type, codec, handler)` registered
 * one handler for both flows, and `DirectionalPayloadHandler(client, server)` dispatched on the context flow. In
 * 26.1.2 the same three-argument overloads register the handler for serverbound payloads only (the client handler
 * must come from `RegisterClientPayloadHandlersEvent`) and the four-argument overloads take
 * `(type, codec, serverHandler, clientHandler)`; `DirectionalPayloadHandler` is gone.
 *
 * Each such call becomes a call of a generated helper that receives the registrar and the source arguments in
 * their source order (so every expression is evaluated once, in order) and registers the 1.21.1 handler for both
 * flows, or the directional pair as server and client handler. An unbindable call fails closed, because the
 * unmigrated target overload compiles and silently drops the client handler.
 */
internal class Neo2612PayloadContracts {
    private val users = mutableSetOf<Path>()
    private val itemListUsers = mutableSetOf<Path>()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        // 1.21.1 ItemStack.java:176-178. The optional list codec has a different
        // empty-stack contract. Retain the strict element codec and NonNullList factory.
        fun listRead(node: Expression, field: com.github.javaparser.resolution.declarations.ResolvedValueDeclaration?) {
            if (field == null || !field.isField) return
            val member = field.asField()
            if (!member.isStatic || member.declaringType().qualifiedName != ITEM_STACK) return
            val target = helper(project).substringBeforeLast('.') + ".LegacyItemStackCodecs.LIST_STREAM_CODEC"
            itemListUsers.add(project)
            actions += node to { node.replace(StaticJavaParser.parseExpression(target)) }
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString == "LIST_STREAM_CODEC")
                listRead(access, runCatching { Neo2612Resolution.field(access, types) }.getOrNull())
        }
        val staticFields = unit.imports.filter { it.isStatic &&
            (it.nameAsString == "$ITEM_STACK.LIST_STREAM_CODEC" || it.isAsterisk && it.nameAsString == ITEM_STACK) }
        if (staticFields.isNotEmpty()) {
            for (access in unit.findAll(NameExpr::class.java)) {
                if (access.nameAsString == "LIST_STREAM_CODEC") listRead(access, runCatching { access.resolve() }.getOrNull())
            }
            staticFields.filterNot { it.isAsterisk }.forEach { imported ->
                actions += imported to { imported.remove() }
            }
        }
        val replacedDirectional = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in BIDIRECTIONAL || call.arguments.size != 3) continue
            val resolved = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(REGISTRAR), types)) continue
                throw IllegalArgumentException("Cannot bind bidirectional payload registration $call: ${failure.message}")
            }
            if (resolved.declaringType().qualifiedName != REGISTRAR) continue
            val helper = helper(project)
            val handler = call.getArgument(2)
            val directional = (handler as? ObjectCreationExpr)?.takeIf { creation ->
                creation.arguments.size == 2 && !creation.anonymousClassBody.isPresent &&
                    runCatching { creation.resolve().declaringType().qualifiedName }.getOrNull() == DIRECTIONAL
            }
            if (directional != null) replacedDirectional.add(directional)
            users.add(project)
            actions += call to {
                // Move the source nodes so later contracts on them still reach them.
                val receiver: Expression = call.scope.orElse(null) ?: ThisExpr()
                val sources = call.arguments.take(2) + (directional?.arguments?.toList() ?: listOf(handler))
                call.setScope(StaticJavaParser.parseExpression(helper))
                call.setArguments(NodeList(listOf(receiver) + sources))
            }
        }
        if (replacedDirectional.isNotEmpty()) {
            val remainingDirectional = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { t ->
                t.nameAsString == "DirectionalPayloadHandler" &&
                    replacedDirectional.none { dir -> t.findAncestor(ObjectCreationExpr::class.java).orElse(null) === dir }
            } || unit.findAll(NameExpr::class.java).any { it.nameAsString == "DirectionalPayloadHandler" }
            if (!remainingDirectional) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == DIRECTIONAL }
                    .forEach { imported -> actions += imported to { imported.remove() } }
            }
        }
        return actions
    }

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Payload registration adapter needs a literal owning mod_id or rootProject.name" }
        return "com.modporter.generated.$owner.v2612.network.LegacyPayloadRegistration"
    }

    fun generated(project: Path): Map<Path, String> {
        val output = linkedMapOf<Path, String>()
        if (project in itemListUsers) {
            val pkg = helper(project).substringBeforeLast('.')
            output[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemStackCodecs.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $pkg;

                import java.util.List;
                import net.minecraft.core.NonNullList;
                import net.minecraft.network.RegistryFriendlyByteBuf;
                import net.minecraft.network.codec.ByteBufCodecs;
                import net.minecraft.network.codec.StreamCodec;
                import net.minecraft.world.item.ItemStack;

                public final class LegacyItemStackCodecs {
                    private LegacyItemStackCodecs() {}
                    public static final StreamCodec<RegistryFriendlyByteBuf, List<ItemStack>> LIST_STREAM_CODEC =
                        ItemStack.STREAM_CODEC.apply(ByteBufCodecs.collection(NonNullList::createWithCapacity));
                }
            """.trimIndent() + "\n"
        }
        if (project !in users) return output
        val qualified = helper(project)
        val source = buildString {
            appendLine("// SPDX-License-Identifier: Apache-2.0")
            appendLine("package ${qualified.substringBeforeLast('.')};")
            appendLine()
            appendLine("import net.minecraft.network.FriendlyByteBuf;")
            appendLine("import net.minecraft.network.RegistryFriendlyByteBuf;")
            appendLine("import net.minecraft.network.codec.StreamCodec;")
            appendLine("import net.minecraft.network.protocol.common.custom.CustomPacketPayload;")
            appendLine("import net.neoforged.neoforge.network.handling.IPayloadHandler;")
            appendLine("import net.neoforged.neoforge.network.registration.PayloadRegistrar;")
            appendLine()
            appendLine("/** NeoForge 1.21.1 bidirectional registrations: one handler for both flows, or a client/server pair. */")
            appendLine("public final class ${qualified.substringAfterLast('.')} {")
            appendLine("    private ${qualified.substringAfterLast('.')}() {")
            appendLine("    }")
            for ((name, buffer) in listOf("playBidirectional" to "RegistryFriendlyByteBuf", "configurationBidirectional" to "FriendlyByteBuf",
                    "commonBidirectional" to "FriendlyByteBuf")) {
                appendLine()
                appendLine("    public static <T extends CustomPacketPayload> PayloadRegistrar $name(PayloadRegistrar registrar, CustomPacketPayload.Type<T> type,")
                appendLine("            StreamCodec<? super $buffer, T> codec, IPayloadHandler<T> handler) {")
                appendLine("        return registrar.$name(type, codec, handler, handler);")
                appendLine("    }")
                appendLine()
                appendLine("    public static <T extends CustomPacketPayload> PayloadRegistrar $name(PayloadRegistrar registrar, CustomPacketPayload.Type<T> type,")
                appendLine("            StreamCodec<? super $buffer, T> codec, IPayloadHandler<T> clientSide, IPayloadHandler<T> serverSide) {")
                appendLine("        return registrar.$name(type, codec, serverSide, clientSide);")
                appendLine("    }")
            }
            appendLine("}")
        }
        output[project.resolve("src/main/java/${qualified.replace('.', '/')}.java")] = source
        return output
    }

    companion object {
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val DISTRIBUTOR = "net.neoforged.neoforge.network.PacketDistributor"

        // An older intermediate port may have inferred the direction from a package name.
        // Only repair a server registration when the SDK distributor and the payload type
        // both resolve, every observed send of that type is clientbound, and the registration
        // names that same TYPE and STREAM_CODEC. Never broaden an explicit client registration.
        fun clientOnlySends(calls: Map<String, List<MethodCallExpr>>, types: TypeSolver): Set<String> {
            val clients = mutableSetOf<String>()
            val servers = mutableSetOf<String>()
            for ((name, start) in mapOf("sendToPlayer" to 1, "sendToAllPlayers" to 0,
                    "sendToPlayersInDimension" to 1, "sendToPlayersNear" to 6,
                    "sendToPlayersTrackingEntity" to 1, "sendToPlayersTrackingEntityAndSelf" to 1,
                    "sendToPlayersTrackingChunk" to 2, "sendToServer" to 0)) {
                for (send in calls[name].orEmpty()) {
                    val method = runCatching { Neo2612Resolution.method(send, types) }.getOrNull() ?: continue
                    if (method.declaringType().qualifiedName != DISTRIBUTOR) continue
                    for (payload in send.arguments.drop(start)) {
                        val owner = runCatching { payload.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull() ?: continue
                        if (name == "sendToServer") servers += owner else clients += owner
                    }
                }
            }
            return clients - servers
        }

        fun repairClientSends(unit: CompilationUnit, clientSends: Set<String>, types: TypeSolver): List<() -> Unit> {
            if (clientSends.isEmpty()) return emptyList()
            val actions = mutableListOf<() -> Unit>()
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "playToServer" || call.arguments.size != 3) continue
                val receiver = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }
                    .getOrNull() ?: continue
                if (receiver != REGISTRAR) continue
                fun owner(index: Int, name: String): String? {
                    val ref = call.getArgument(index) as? FieldAccessExpr ?: return null
                    if (ref.nameAsString != name) return null
                    return runCatching { ref.resolve().asField().takeIf { it.isStatic }?.declaringType()?.qualifiedName }.getOrNull()
                }
                val packet = owner(0, "TYPE") ?: continue
                if (packet in clientSends && owner(1, "STREAM_CODEC") == packet) {
                    actions += { call.setName("playToClient") }
                }
            }
            return actions
        }

        private const val REGISTRAR = "net.neoforged.neoforge.network.registration.PayloadRegistrar"
        private const val DIRECTIONAL = "net.neoforged.neoforge.network.handling.DirectionalPayloadHandler"
        private val BIDIRECTIONAL = setOf("playBidirectional", "configurationBidirectional", "commonBidirectional")
        val names = listOf(REGISTRAR, DIRECTIONAL)
    }
}
