package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import java.nio.file.Path

/** Keep Create's registered client commands when Catnip no longer supplies their payload. */
internal class Neo2612CreateSimpleActions(private val project: Path, private val enabled: Boolean) {
    private var clientActions = emptyList<String>()
    private var senders = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }
        val owner = unit.primaryType.orElse(null)
        if (owner?.fullyQualifiedName?.orElse(null) == "com.simibubi.create.infrastructure.command.SimpleCreateActions") {
            val method = owner.getMethodsByName("experimentalLighting").single()
            val call = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "set" }
            val field = call.scope.orElseThrow().asFieldAccessExpr()
            require(field.toString() == "NeoForgeConfig.CLIENT.experimentalForgeLightPipelineEnabled" &&
                call.arguments.single().toString() == "true")
            val oldConfig = imports.single { it.nameAsString == "net.neoforged.neoforge.common.NeoForgeConfig" }
            return listOf({
                field.setScope(StaticJavaParser.parseExpression<FieldAccessExpr>("net.neoforged.neoforge.client.config.NeoForgeClientConfig.INSTANCE"))
                field.setName("enhancedLighting")
                oldConfig.remove()
            })
        }
        val packetImport = imports.singleOrNull { it.nameAsString == LEGACY_PACKET }
        if (packetImport != null) {
            val packets = unit.primaryType.orElseThrow() as EnumDeclaration
            require(packets.fullyQualifiedName.orElse(null) == "com.simibubi.create.AllPackets")
            val block = packets.members.filterIsInstance<InitializerDeclaration>().single { it.isStatic }
            val calls = block.body.statements.map { it.asExpressionStmt().expression.asMethodCallExpr() }
            require(calls.size == 9 && calls.all { it.nameAsString == "addAction" && it.arguments.size == 2 &&
                it.scope.orElse(null)?.toString() == "ClientboundSimpleActionPacket" }) {
                "Create's original Catnip command registrations changed"
            }
            val names = calls.map { it.getArgument(0).asStringLiteralExpr().asString() }
            require(names.toSet().size == names.size) { "Create has duplicate Catnip client commands" }
            clientActions = calls.map { "Map.entry(${it.getArgument(0)}, ${it.getArgument(1)})" }
            val actionImport = imports.single { it.nameAsString == "com.simibubi.create.infrastructure.command.SimpleCreateActions" }
            return listOf({
                block.remove()
                packetImport.remove()
                actionImport.remove()
            })
        }
        val service = imports.singleOrNull { it.nameAsString == "net.createmod.catnip.platform.CatnipServices" } ?: return emptyList()
        val calls = unit.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "simpleActionToClient" && it.scope.orElse(null)?.toString() == "CatnipServices.NETWORK"
        }
        if (calls.isEmpty()) return emptyList()
        require(calls.all { it.arguments.size == 3 }) { "Create's legacy Catnip command sender changed" }
        senders = true
        return listOf({
            for (call in calls) {
                call.setScope(StaticJavaParser.parseExpression(TARGET))
                call.setName("send")
            }
            if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "CatnipServices" }) service.remove()
        })
    }

    fun generated(): Map<Path, String> {
        if (clientActions.isEmpty() && !senders) return emptyMap()
        require(clientActions.isNotEmpty()) { "Create's legacy client commands have no registration source" }
        val template = requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/LegacyCreateSimpleAction.java.template"
        )).bufferedReader().use { it.readText() }
        val output = project.resolve("src/main/java/${TARGET.replace('.', '/')}.java")
        return mapOf(output to template.replace("@CLIENT_ACTIONS@", clientActions.joinToString(",\n            ")))
    }

    private companion object {
        const val LEGACY_PACKET = "net.createmod.catnip.net.packets.ClientboundSimpleActionPacket"
        const val TARGET = "com.modporter.generated.create.v2612.network.LegacyCreateSimpleAction"
    }
}
