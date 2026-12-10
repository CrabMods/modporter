package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import java.nio.file.Path

/** Keep registered Catnip client commands when Catnip no longer supplies their payload. */
internal class Neo2612CatnipSimpleActions(private val project: Path, private val enabled: Boolean) {
    private val ownerId by lazy {
        requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Catnip simple actions require a mod_id or rootProject.name"
        }
    }
    private val modId by lazy { Neo2612ModMetadata.modIdOrNull(project) ?: ownerId }
    private val targetPkg by lazy { "com.modporter.generated.$ownerId.v2612.network" }
    private val targetType by lazy { "$targetPkg.LegacyCatnipSimpleAction" }
    private var clientActions = emptyList<String>()
    private var actionImports = linkedSetOf<String>()
    private var registrarVersion = "\"1\""
    private var senders = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }

        val oldConfig = imports.singleOrNull { it.nameAsString == "net.neoforged.neoforge.common.NeoForgeConfig" }
        if (oldConfig != null) {
            val fields = unit.findAll(FieldAccessExpr::class.java).filter {
                it.toString() == "NeoForgeConfig.CLIENT.experimentalForgeLightPipelineEnabled"
            }
            if (fields.isNotEmpty()) {
                actions += {
                    fields.forEach { field ->
                        field.setScope(StaticJavaParser.parseExpression<FieldAccessExpr>("net.neoforged.neoforge.client.config.NeoForgeClientConfig.INSTANCE"))
                        field.setName("enhancedLighting")
                    }
                    if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "NeoForgeConfig" }) {
                        oldConfig.remove()
                    }
                }
            }
        }

        val packetImport = imports.singleOrNull { it.nameAsString == LEGACY_PACKET }
        if (packetImport != null) {
            val primary = unit.primaryType.orElseThrow()
            val blocks = primary.members.filterIsInstance<InitializerDeclaration>().filter { block ->
                block.isStatic && block.body.statements.isNotEmpty() && block.body.statements.all { stmt ->
                    val call = (stmt as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr
                    call != null && call.nameAsString == "addAction" && call.arguments.size == 2 &&
                        call.scope.orElse(null)?.toString() == "ClientboundSimpleActionPacket"
                }
            }
            if (blocks.isNotEmpty()) {
                val calls = blocks.flatMap { it.body.statements.map { s -> s.asExpressionStmt().expression.asMethodCallExpr() } }
                val names = calls.map { it.getArgument(0).asStringLiteralExpr().asString() }
                require(names.toSet().size == names.size) { "Duplicate Catnip client commands registered" }
                clientActions = calls.map { "Map.entry(${it.getArgument(0)}, ${it.getArgument(1)})" }
                val usedNames = calls.flatMap { it.getArgument(1).findAll(NameExpr::class.java).map { n -> n.nameAsString } }.toSet()
                val usedActionImports = imports.filter { it.nameAsString.substringAfterLast('.') in usedNames }
                usedActionImports.forEach { actionImports += it.nameAsString }
                registrarVersion = extractRegistrarVersion(unit, primary.fullyQualifiedName.orElse(null))
                actions += {
                    blocks.forEach { check(it.remove()) }
                    if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "ClientboundSimpleActionPacket" }) {
                        packetImport.remove()
                    }
                    usedActionImports.forEach { imp ->
                        val simple = imp.nameAsString.substringAfterLast('.')
                        if (unit.findAll(NameExpr::class.java).none { it.nameAsString == simple } &&
                            unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString == simple }) {
                            imp.remove()
                        }
                    }
                }
            }
        }

        val service = imports.singleOrNull { it.nameAsString == "net.createmod.catnip.platform.CatnipServices" }
        if (service != null) {
            val calls = unit.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == "simpleActionToClient" && it.scope.orElse(null)?.toString() == "CatnipServices.NETWORK"
            }
            if (calls.isNotEmpty()) {
                require(calls.all { it.arguments.size == 3 }) { "Legacy Catnip simple action sender changed" }
                senders = true
                actions += {
                    for (call in calls) {
                        call.setScope(StaticJavaParser.parseExpression(targetType))
                        call.setName("send")
                    }
                    if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "CatnipServices" }) service.remove()
                }
            }
        }
        return actions
    }

    private fun extractRegistrarVersion(unit: CompilationUnit, primaryFqn: String?): String {
        val registerMethod = unit.findAll(MethodDeclaration::class.java).firstOrNull { method ->
            method.parameters.any { it.typeAsString.endsWith("RegisterPayloadHandlersEvent") }
        } ?: return "\"1\""
        val registrarCall = registerMethod.findAll(MethodCallExpr::class.java).firstOrNull {
            it.nameAsString == "registrar" && it.arguments.size == 1
        } ?: return "\"1\""
        val arg = registrarCall.getArgument(0)
        return when {
            arg.isStringLiteralExpr -> arg.toString()
            arg is NameExpr && primaryFqn != null -> "$primaryFqn.${arg.nameAsString}"
            else -> "\"1\""
        }
    }

    fun generated(): Map<Path, String> {
        if (clientActions.isEmpty() && !senders) return emptyMap()
        require(clientActions.isNotEmpty()) { "Legacy client simple-action commands have no registration source" }
        val template = requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/LegacyCatnipSimpleAction.java.template"
        )).bufferedReader().use { it.readText() }
        val importsBlock = actionImports.joinToString("\n") { "import $it;" }
        val output = project.resolve("src/main/java/${targetType.replace('.', '/')}.java")
        return mapOf(
            output to template
                .replace("@PACKAGE@", targetPkg)
                .replace("@ACTION_IMPORTS@", importsBlock)
                .replace("@MODID@", modId)
                .replace("@REGISTRAR_VERSION@", registrarVersion)
                .replace("@CLIENT_ACTIONS@", clientActions.joinToString(",\n            "))
        )
    }

    private companion object {
        const val LEGACY_PACKET = "net.createmod.catnip.net.packets.ClientboundSimpleActionPacket"
    }
}
